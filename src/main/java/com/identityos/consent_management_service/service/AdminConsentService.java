package com.identityos.consent_management_service.service;

import com.identityos.consent_management_service.repository.ElementRepository;
import com.identityos.consent_management_service.web.ApiException;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly=true)
public class AdminConsentService {
  private static final String FROM="""
      from consents c join business_processes bp on bp.public_id=c.business_process_id
      join consent_purposes cp on cp.public_id=c.consent_purpose_id
      join processing_purposes pp on pp.public_id=c.processing_purpose_id
      join business_process_rules r on r.public_id=c.business_process_rule_id
        and r.business_process_id=bp.id and r.consent_purpose_id=cp.id and r.processing_purpose_id=pp.id
      """;
  private static final String COLUMNS="""
      c.*,bp.name as template_name,bp.code as template_code,bp.version as template_version,
      cp.name as purpose_name,pp.name as activity_name,pp.user_attribute_names as available_attributes,
      r.mandatory,r.revocable_by_principal as revocable,r.reconsentable_by_principal as reconsentable,
      (not r.mandatory and r.revocable_by_principal and c.status='accepted' and not c.is_expired
       and (c.expires_at is null or c.expires_at>current_timestamp)) as can_revoke,
      (not r.mandatory and r.reconsentable_by_principal and c.status in ('accepted','revoked','expired')
       and c.data_retention_action_triggered_at is null
       and not exists(select 1 from notices child where child.for_minor=true and child.business_process_id=bp.id
         and child.data_principal_id=c.data_principal_id and child.reference_id=c.reference_id)) as can_update,
      (select m.consent_duration from business_processes_to_consent_purposes m
        where m.business_process_id=bp.id and m.consent_purpose_id=cp.id) as renewal_duration
      """;
  private final ElementRepository repo;
  private final NoticeAuditService centralAudit;
  public AdminConsentService(ElementRepository repo,NoticeAuditService centralAudit) {this.repo=repo;this.centralAudit=centralAudit;}

  public Map<String,Object> list(String q,int offset,int limit) {
    if(offset<0 || limit<1 || limit>100 || q.length()>255) throw bad("Invalid search or pagination.");
    String where=" where (r.revocable_by_principal or r.reconsentable_by_principal) and position(lower(?) in lower(concat_ws(' ',c.data_principal_id,c.public_id,c.reference_id,bp.name,cp.name,pp.name)))>0 ";
    long count=repo.jdbc().queryForObject("select count(*) "+FROM+where,Long.class,q);
    return Map.of("items",repo.rows("select "+COLUMNS+FROM+where+" order by c.updated_at desc,c.id desc limit ? offset ?",q,limit,offset),"total",count,"offset",offset,"limit",limit);
  }

  private Map<String,Object> locked(String id) {
    try {UUID.fromString(id);} catch(Exception error) {throw bad("A valid consent identifier is required.");}
    var rows=repo.rows("select "+COLUMNS+FROM+" where c.public_id=? for update of c,r",id);
    if(rows.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND,"Consent record was not found.");
    var record=rows.get(0);
    if(Boolean.TRUE.equals(record.get("mandatory"))) throw new ApiException(HttpStatus.FORBIDDEN,"Mandatory consent cannot be updated or revoked by an administrator.");
    return record;
  }
  private void fresh(Map<String,Object> record,String expected) {
    if(!Objects.equals(record.get("updatedAt"),expected)) throw new ApiException(HttpStatus.CONFLICT,"This consent changed. Refresh the list before trying again.");
  }

  @Transactional
  public Map<String,Object> revoke(String id,String expected,String reason,String actor) {
    var record=locked(id);
    if(!Boolean.TRUE.equals(record.get("revocable"))) throw new ApiException(HttpStatus.FORBIDDEN,"The notice template does not allow revocation for this activity.");
    if("revoked".equals(record.get("status"))) return record;
    fresh(record,expected);
    if(!Boolean.TRUE.equals(record.get("canRevoke"))) throw new ApiException(HttpStatus.CONFLICT,"Only active accepted consent can be revoked.");
    repo.jdbc().update("update consents set status='revoked',updated_at=clock_timestamp() where public_id=?",id);
    audit(id,"REVOKED",reason,actor,Map.of("previousStatus",record.get("status")));
    centralAudit.enqueueAdminConsent(id,"CONSENT_REVOKED",actor,reason);
    return repo.rows("select "+COLUMNS+FROM+" where c.public_id=?",id).get(0);
  }

  @Transactional
  public Map<String,Object> renew(String id,String expected,String reason,String actor) {
    var record=locked(id);
    if(!Boolean.TRUE.equals(record.get("reconsentable"))) throw new ApiException(HttpStatus.FORBIDDEN,"The notice template does not allow renewal for this activity.");
    fresh(record,expected);
    if(!Boolean.TRUE.equals(record.get("canUpdate"))) throw new ApiException(HttpStatus.CONFLICT,"This consent cannot be renewed. A new notice may be required.");
    Object duration=record.get("renewalDuration");
    repo.jdbc().update("""
        update consents set status='accepted',is_expired=false,consent_duration=?,
          expires_at=case when ?::double precision is null then null
            else clock_timestamp()+(?::double precision * interval '1 hour') end,
          updated_at=clock_timestamp() where public_id=?
        """,duration,duration,duration,id);
    var changes=new LinkedHashMap<String,Object>();changes.put("previousStatus",record.get("status"));
    changes.put("previousExpiresAt",record.get("expiresAt"));changes.put("renewalDurationHours",duration);
    audit(id,"RENEWED",reason,actor,changes);
    centralAudit.enqueueAdminConsent(id,"CONSENT_RENEWED",actor,reason);
    return repo.rows("select "+COLUMNS+FROM+" where c.public_id=?",id).get(0);
  }
  private void audit(String id,String action,String reason,String actor,Map<String,Object> changes) {
    var details=new LinkedHashMap<String,Object>(changes);details.put("reason",reason);details.put("performedBy","ADMIN");
    repo.jdbc().update("insert into consent_audit_trail(public_id,consent_id,data_principal_id,action,actor,details) select ?,public_id,data_principal_id,?,?,?::jsonb from consents where public_id=?",UUID.randomUUID().toString(),action,actor,repo.json(details),id);
  }
  private ApiException bad(String message) {return new ApiException(HttpStatus.BAD_REQUEST,message);}
}
