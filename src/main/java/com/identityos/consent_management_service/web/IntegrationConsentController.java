package com.identityos.consent_management_service.web;
import com.identityos.consent_management_service.repository.ElementRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.HttpStatus;
@RestController
@RequestMapping("/api/v1/consent/integration")
public class IntegrationConsentController {
  public record Check(@NotBlank @Size(max=255) String principal,@NotBlank @Size(max=100) String purposeCode,
                      @NotNull @Size(max=100) List<@NotBlank String> attributes) {}
  public record Issue(@NotBlank @Size(max=32000) String subjectToken,@NotBlank @Size(max=50) String templateCode) {
    @Override public String toString() { return "IntegrationNoticeIssue[redacted]"; }
  }
  private final ElementRepository repo;
  private final com.identityos.consent_management_service.service.RegistrationNoticeService notices;
  private final JwtDecoder decoder;
  public IntegrationConsentController(ElementRepository repo,
      com.identityos.consent_management_service.service.RegistrationNoticeService notices,JwtDecoder decoder) { this.repo=repo;this.notices=notices;this.decoder=decoder; }
  @PostMapping("/notices") @org.springframework.transaction.annotation.Transactional
  public Object issue(@AuthenticationPrincipal Jwt caller,@Valid @RequestBody Issue request) {
    String app=caller.getClaimAsString("application_id"),org=caller.getClaimAsString("organization_id");
    if(!caller.getAudience().contains("identity-os-services") || app==null || org==null
        || !("identityos-"+app+"-service").equals(caller.getClaimAsString("azp")))
      throw new ApiException(HttpStatus.FORBIDDEN,"Registered integration service required");
    final Jwt subject;
    try { subject=decoder.decode(request.subjectToken()); }
    catch(org.springframework.security.oauth2.jwt.JwtException invalid) { throw new ApiException(HttpStatus.UNAUTHORIZED,"Invalid subject access token"); }
    if(!subject.getAudience().contains(app) || !app.equals(subject.getClaimAsString("application_id"))
        || !("identityos-"+app).equals(subject.getClaimAsString("azp")) || !org.equals(subject.getClaimAsString("organization_id")))
      throw new ApiException(HttpStatus.FORBIDDEN,"Subject does not belong to the calling application");
    // Published template must explicitly belong to the organization's business-unit code.
    if(repo.rows("select bp.id from business_processes bp join business_units bu on bu.id=bp.business_unit_id where bp.code=? and bu.code=? and bp.status='published' and bu.active=true",request.templateCode(),org).isEmpty())
      throw new ApiException(HttpStatus.NOT_FOUND,"Published template for this organization not found");
    var notice=notices.create(app,subject.getSubject(),request.templateCode());
    if(repo.rows("select n.id from notices n join business_processes bp on bp.id=n.business_process_id join business_units bu on bu.id=bp.business_unit_id where n.public_id=? and bu.code=?",notice.get("id"),org).isEmpty())
      throw new ApiException(HttpStatus.CONFLICT,"Latest template version belongs to another organization");
    repo.jdbc().update("insert into notice_metadata(notice_id,key,value) select id,'integration_subject',? from notices where public_id=?",subject.getSubject(),notice.get("id"));
    repo.jdbc().update("insert into notice_metadata(notice_id,key,value) select id,'integration_organization',? from notices where public_id=?",org,notice.get("id"));
    // Creation queued its audit before integration metadata existed. Bind that
    // event in this same transaction so tenant-filtered audit reads can see it.
    repo.jdbc().update("update notice_metadata set value=jsonb_set(value::jsonb,'{organizationId}',to_jsonb(?::text))::text where key='catalogue_audit_pending' and notice_id=(select id from notices where public_id=?)",org,notice.get("id"));
    return notice;
  }
  @PostMapping("/check") public Object check(@AuthenticationPrincipal Jwt caller,@Valid @RequestBody Check request) {
    String app=caller.getClaimAsString("application_id");
    if(!caller.getAudience().contains("identity-os-services") || app==null
        || !("identityos-"+app+"-service").equals(caller.getClaimAsString("azp")))
      throw new ApiException(HttpStatus.FORBIDDEN,"Registered integration service required");
    // Match the exact original principal/reference/template, purpose and application metadata.
    // A single active grant must cover the entire requested attribute set.
    var receipts=repo.rows("""
        select c.public_id,c.expires_at,cp.version as purpose_version from consents c
        join consent_purposes cp on cp.public_id=c.consent_purpose_id
        join business_processes bp on bp.public_id=c.business_process_id
        join business_units bu on bu.public_id=c.business_unit_id
        join notices n on n.business_process_id=bp.id and n.data_principal_id=c.data_principal_id
          and n.reference_id=c.reference_id
        where c.data_principal_id=? and cp.code=? and c.status='accepted' and c.is_expired=false
          and (c.expires_at is null or c.expires_at>now()) and c.data_retention_action_triggered_at is null
          and bu.active=true and bp.status='published' and cp.status='published'
          and c.user_attribute_names @> ?::text[]
          and exists(select 1 from notice_metadata nm where nm.notice_id=n.id and nm.key='client_id' and nm.value=?)
          and exists(select 1 from notice_metadata nm where nm.notice_id=n.id and nm.key='integration_subject' and nm.value=?)
          and exists(select 1 from notice_metadata nm where nm.notice_id=n.id and nm.key='integration_organization' and nm.value=?)
        order by c.updated_at desc limit 1
        """,request.principal(),request.purposeCode(),repo.array(request.attributes()),app,request.principal(),caller.getClaimAsString("organization_id"));
    return Map.of("valid",!receipts.isEmpty(),"receipts",receipts,"checkedAt",java.time.Instant.now().toString());
  }
}
