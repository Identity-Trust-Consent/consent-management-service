package com.identityos.consent_management_service.web;

import com.identityos.consent_management_service.repository.ElementRepository;
import java.util.*;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
public class GivenConsentController {
  private final ElementRepository repo;
  public GivenConsentController(ElementRepository repo) { this.repo=repo; }

  @GetMapping("/api/v1/consent/given")
  public ResponseEntity<?> given(@AuthenticationPrincipal Jwt user,@RequestParam("client_id") String app) {
    var principals=principals(user,app);
    var rows=repo.rows("""
        select c.public_id,c.status::text,c.is_expired,c.inserted_at,c.expires_at,c.user_attribute_names,
          bp.name as process_name,bp.version as process_version,bu.name as unit_name,
          cp.name as purpose_name,cp.description as purpose_description,
          pp.name as processing_name,pp.description as processing_description,
          r.mandatory,r.reconsentable_by_principal,r.revocable_by_principal,
          (select a.details from consent_audit_trail a where a.consent_id=c.public_id
            and a.action='GRANTED' order by a.timestamp desc,a.id desc limit 1) as consent_evidence,
          exists(select 1 from notices child where child.business_process_id=bp.id
            and child.reference_id=c.reference_id and child.data_principal_id=c.data_principal_id
            and child.for_minor=true) as for_minor
        from consents c
        join business_processes bp on bp.public_id=c.business_process_id
        join business_units bu on bu.public_id=c.business_unit_id
        join consent_purposes cp on cp.public_id=c.consent_purpose_id
        join processing_purposes pp on pp.public_id=c.processing_purpose_id
        join business_process_rules r on r.public_id=c.business_process_rule_id
        where c.data_principal_id=any(?::text[])
          and exists(select 1 from notices n join notice_metadata nm on nm.notice_id=n.id
            where n.business_process_id=bp.id and n.reference_id=c.reference_id
              and n.data_principal_id=c.data_principal_id and nm.key='client_id' and nm.value=?)
        order by c.inserted_at desc,c.id desc
        """,repo.array(principals),app);
    var consents=new ArrayList<Map<String,Object>>();
    for(var row:rows) {
      var item=new LinkedHashMap<String,Object>();
      item.put("publicId",row.get("publicId"));
      boolean expired=Boolean.TRUE.equals(row.get("isExpired"));
      Object expires=row.get("expiresAt");
      if(expires!=null) {
        try { expired |= java.time.Instant.parse(expires.toString()).isBefore(java.time.Instant.now()); }
        catch(java.time.format.DateTimeParseException ignored) { }
      }
      item.put("status",expired && "accepted".equals(row.get("status")) ? "expired" : row.get("status"));
      item.put("insertedAt",row.get("insertedAt")); item.put("expiresAt",expires);
      item.put("userAttributeNames",row.get("userAttributeNames"));
      item.put("businessProcess",fields(row,"name","processName","version","processVersion"));
      item.put("businessUnit",fields(row,"name","unitName"));
      item.put("consentPurpose",fields(row,"name","purposeName","description","purposeDescription"));
      item.put("processingPurpose",fields(row,"name","processingName","description","processingDescription"));
      item.put("businessProcessRule",fields(row,"mandatory","mandatory","reconsentableByPrincipal","reconsentableByPrincipal","revocableByPrincipal","revocableByPrincipal"));
      item.putAll(parentDetails(row));
      consents.add(item);
    }
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("consents",consents));
  }

  static Map<String,Object> parentDetails(Map<String,Object> row) {
    Map<?,?> evidence=row.get("consentEvidence") instanceof Map<?,?> value ? value : Map.of();
    boolean minor=Boolean.TRUE.equals(row.get("forMinor")) || Boolean.TRUE.equals(evidence.get("forMinor"));
    var result=new LinkedHashMap<String,Object>();
    result.put("forMinor",minor);
    if(minor) {
      Map<?,?> saved=evidence.get("guardian") instanceof Map<?,?> value ? value : Map.of();
      var guardian=new LinkedHashMap<String,Object>();
      for(String key:List.of("name","email","relationship","verificationMethod","mode","identityVerified","recordedAt","adultDeclared","authorityDeclared","emailVerified","emailVerifiedAt")) {
        if(saved.containsKey(key)) guardian.put(key,saved.get(key));
      }
      result.put("guardian",guardian);
    }
    return result;
  }

  // Use only signed identity claims; never accept a principal supplied by the browser.
  static List<String> principals(Jwt user,String app) {
    if(user==null) throw new ApiException(HttpStatus.UNAUTHORIZED,"Sign in to view your consents.");
    String username=user.getClaimAsString("preferred_username");
    String bound=user.getClaimAsString("application_id");
    if(app==null || !app.matches("app_[A-Za-z0-9]+")
        || (bound!=null ? !app.equals(bound) : username==null || !username.startsWith(app+"_")))
      throw new ApiException(HttpStatus.FORBIDDEN,"This identity does not belong to the requested application.");
    var ids=new LinkedHashSet<String>();
    ids.add(user.getSubject());
    if(username!=null && username.startsWith(app+"_")) ids.add(username.substring(app.length()+1));
    String email=user.getClaimAsString("email");
    if(Boolean.TRUE.equals(user.getClaimAsBoolean("email_verified")) && email!=null && !email.isBlank()) ids.add(email);
    String phone=user.getClaimAsString("phone_number");
    if(Boolean.TRUE.equals(user.getClaimAsBoolean("phone_number_verified")) && phone!=null && !phone.isBlank()) ids.add(phone);
    return new ArrayList<>(ids);
  }

  private static Map<String,Object> fields(Map<String,Object> row,String... names) {
    var result=new LinkedHashMap<String,Object>();
    for(int i=0;i<names.length;i+=2) result.put(names[i],row.get(names[i+1]));
    return result;
  }
}
