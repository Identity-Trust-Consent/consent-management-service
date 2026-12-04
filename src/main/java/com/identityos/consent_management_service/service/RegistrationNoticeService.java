package com.identityos.consent_management_service.service;

import com.identityos.consent_management_service.repository.ElementRepository;
import com.identityos.consent_management_service.web.ApiException;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.annotation.Transactional;

/** Anonymous registration notices use an unguessable capability, never administrator access. */
@Service
@Transactional
public class RegistrationNoticeService {
  private final ElementRepository repo;
  private final NoticeAuditService audit;
  private final GuardianEmailOtpService guardianEmailOtp;
  @Value("${consent.guardian.demo-enabled:false}") private boolean guardianDemoEnabled;
  @Value("${identity-os.guardian.service-secret:${GUARDIAN_CONSENT_SERVICE_SECRET:}}") private String guardianServiceSecret;
  private final SecureRandom random = new SecureRandom();
  public RegistrationNoticeService(ElementRepository repo,NoticeAuditService audit,GuardianEmailOtpService guardianEmailOtp) { this.repo=repo;this.audit=audit;this.guardianEmailOtp=guardianEmailOtp; }

  @Transactional(readOnly=true)
  public List<Map<String,Object>> history(String secret,String clientId,String principal,String guardianEmail) {
    if(guardianServiceSecret==null || guardianServiceSecret.length()<32 || secret==null
        || !MessageDigest.isEqual(guardianServiceSecret.getBytes(StandardCharsets.UTF_8),secret.getBytes(StandardCharsets.UTF_8)))
      throw new ApiException(HttpStatus.FORBIDDEN,"Invalid consent history service credentials.");
    String filter=guardianEmail==null ? " and n.for_minor=false" : """
         and n.for_minor=true and exists(select 1 from notice_metadata g
           where g.notice_id=n.id and g.key='guardian_consent_evidence'
             and lower(g.value::jsonb->>'email')=lower(?))
        """;
    Object[] args=guardianEmail==null ? new Object[]{principal,clientId} : new Object[]{principal,clientId,guardianEmail};
    var notices=repo.rows("""
        select n.* from notices n where n.data_principal_id=?
          and n.status='completed'
          and exists(select 1 from notice_metadata m where m.notice_id=n.id and m.key='client_id' and m.value=?)
        """+filter+" order by n.inserted_at desc,n.id desc",args);
    return notices.stream().map(this::present).toList();
  }

  public Map<String,Object> create(String clientId,String principal,String code) {
    return create(clientId,principal,code,null);
  }

  public Map<String,Object> create(String clientId,String principal,String code,String dateOfBirth) {
    if(clientId==null || clientId.isBlank() || clientId.length()>255 || principal==null || principal.isBlank() || principal.length()>255 || code==null || code.isBlank() || code.length()>50)
      throw bad("Application, user identifier and notice template code are required.");
    var templates=repo.rows("select bp.* from business_processes bp join business_units bu on bu.id=bp.business_unit_id where bp.code=? and bp.status='published' and bu.active=true order by bp.version desc limit 1 for share of bp,bu",code);
    if(templates.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND,"No published notice template is available for code '"+code+"'.");
    var template=templates.get(0);
    if(rules(template.get("id")).isEmpty()) throw bad("The notice template must contain at least one processing activity.");
    byte[] bytes=new byte[32];random.nextBytes(bytes);
    String token=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes), id=UUID.randomUUID().toString();
    LocalDate birth=dateOfBirth==null || dateOfBirth.isBlank()?null:birthDate(dateOfBirth);
    boolean minor=birth!=null && isMinor(birth);
    var config=new LinkedHashMap<String,Object>();
    config.put("source","catalogue_registration");config.put("tokenHash",hash(token));config.put("clientId",clientId);
    if(birth!=null) config.put("dateOfBirth",birth.toString());
    int notice=repo.jdbc().queryForObject("""
        insert into notices(public_id,data_principal_id,reference_id,business_process_id,default_language,
          creation_method,created_by_user_id,link_expires_at,notice_config,updated_at)
        values (?,?,?,?,?,'api','catalogue_registration',current_timestamp+interval '24 hours',?::jsonb,current_timestamp) returning id
        """,Integer.class,id,principal.trim(),"registration-"+UUID.randomUUID(),template.get("id"),template.get("defaultLanguage"),repo.json(config));
    repo.jdbc().update("insert into notice_metadata(notice_id,key,value,updated_at) values (?,'client_id',?,current_timestamp)",notice,clientId);
    repo.jdbc().update("update notices set for_minor=? where id=?",minor,notice);
    audit.enqueue(id,"CONSENT_NOTICE_CREATED",List.of());
    var result=view(id,token);result.put("token",token);return result;
  }

  @Transactional(readOnly=true)
  public Map<String,Object> view(String id,String token) { return present(authorize(id,token,false)); }

  @Transactional(readOnly=true)
  public List<Map<String,Object>> guardianHistory(String clientId,String principal,String guardianEmail) {
    var notices=repo.rows("""
      select distinct n.* from notices n
      join consents c on c.request_id=n.public_id and c.data_principal_id=n.data_principal_id
      join consent_audit_trail a on a.consent_id=c.public_id and a.action='GRANTED'
      where n.for_minor=true and n.consent_status='accepted' and n.notice_config->>'clientId'=?
        and n.data_principal_id=? and lower(a.actor)=lower(?)
      order by n.id desc
      """,clientId,principal,guardianEmail);
    return history(notices);
  }

  @Transactional(readOnly=true)
  public List<Map<String,Object>> selfHistory(String clientId,String principal) {
    var notices=repo.rows("""
      select distinct n.* from notices n
      join consents c on c.request_id=n.public_id and c.data_principal_id=n.data_principal_id
      join consent_audit_trail a on a.consent_id=c.public_id and a.action='GRANTED'
      where n.for_minor=false and n.consent_status='accepted' and n.notice_config->>'clientId'=?
        and n.data_principal_id=? and a.actor=n.data_principal_id
      order by n.id desc
      """,clientId,principal);
    return history(notices);
  }

  private List<Map<String,Object>> history(List<Map<String,Object>> notices) {
    var result=new ArrayList<Map<String,Object>>();
    for(var notice:notices) {
      var item=present(notice);
      item.put("givenAt",notice.get("markCompletedTimestamp"));
      var selected=repo.rows("select business_process_rule_id,status from consents where request_id=?",notice.get("publicId"));
      var states=new HashMap<String,Object>();
      selected.forEach(row -> states.put(Objects.toString(row.get("businessProcessRuleId"),""),row.get("status")));
      item.put("activities",rules(notice.get("businessProcessId")).stream().filter(rule -> states.containsKey(Objects.toString(rule.get("publicId"),""))).map(rule -> {
        var activity=new LinkedHashMap<String,Object>();
        for(String key:List.of("name","description","purposeName","mandatory","userAttributeNames","consentDuration")) activity.put(key,rule.get(key));
        activity.put("status",states.get(Objects.toString(rule.get("publicId"),"")));
        return activity;
      }).toList());
      result.add(item);
    }
    return result;
  }

  public Map<String,Object> decide(String id,String token,String decision,List<Integer> selected) {
    return decide(id,token,decision,selected,null);
  }

  public Map<String,Object> decide(String id,String token,String decision,List<Integer> selected,String guardianReference) {
    var notice=authorize(id,token,true);
    if(!Set.of("accepted","rejected").contains(decision==null?"":decision)) throw bad("Choose accepted or rejected.");
    if(!"pending".equals(notice.get("status"))) {
      if(decision.equals(notice.get("consentStatus"))) return present(notice);
      throw new ApiException(HttpStatus.CONFLICT,"This notice has already been answered.");
    }
    var rules=rules(notice.get("businessProcessId"));
    var ids=new HashSet<>(selected==null?List.<Integer>of():selected);
    var available=new HashSet<Integer>();
    for(var rule:rules) {
      int ruleId=((Number)rule.get("id")).intValue();available.add(ruleId);
      if("accepted".equals(decision) && Boolean.TRUE.equals(rule.get("mandatory")) && !ids.contains(ruleId)) throw bad("Select all required processing activities before accepting.");
    }
    if(!available.containsAll(ids)) throw bad("A selected activity does not belong to this notice.");
    if("accepted".equals(decision) && ids.isEmpty()) throw bad("Select at least one processing activity before accepting.");
    var guardian=guardianEvidence(notice);
    if("accepted".equals(decision) && Boolean.TRUE.equals(notice.get("forMinor"))) {

      //if(!guardianDemoEnabled && !"ONBOARDING_MAILBOX".equals(guardian.get("mode"))) throw bad("Parental verification is unavailable. Do not continue registration for a child.");

      if(!guardianDemoEnabled && !"MAILBOX_OTP".equals(guardian.get("mode"))) throw bad("Parental verification is unavailable. Do not continue registration for a child.");

      if(guardian.isEmpty() || !Objects.equals(guardian.get("reference"),guardianReference)) throw bad("Complete the parent or lawful guardian demo validation before accepting.");
    }
    String actor="accepted".equals(decision) && Boolean.TRUE.equals(notice.get("forMinor"))?guardian.get("email").toString():notice.get("dataPrincipalId").toString();
    if("accepted".equals(decision)) for(var rule:rules) {
      if(!ids.contains(((Number)rule.get("id")).intValue())) continue;
      String consent=UUID.randomUUID().toString();
      repo.jdbc().update("""
          insert into consents(public_id,request_id,request_type,reference_id,data_principal_id,
            business_process_id,consent_purpose_id,processing_purpose_id,business_process_rule_id,business_unit_id,
            user_attribute_names,language,status,consent_duration,expires_at,updated_at)
          values (?,?,'grant',?,?,?,?,?,?,?,?,?,'accepted',?,
            case when ?::double precision is null then null else current_timestamp+(?::double precision * interval '1 hour') end,current_timestamp)
          """,consent,id,notice.get("referenceId"),notice.get("dataPrincipalId"),rule.get("processPublicId"),rule.get("purposePublicId"),rule.get("processingPublicId"),rule.get("publicId"),rule.get("unitPublicId"),repo.array(strings(rule.get("userAttributeNames"))),notice.get("defaultLanguage"),rule.get("consentDuration"),rule.get("consentDuration"),rule.get("consentDuration"));
      var evidence=new LinkedHashMap<String,Object>();evidence.put("noticeId",id);evidence.put("source","catalogue_registration");evidence.put("forMinor",notice.get("forMinor"));
      if(Boolean.TRUE.equals(notice.get("forMinor"))) evidence.put("guardian",guardian);
      repo.jdbc().update("insert into consent_audit_trail(public_id,consent_id,data_principal_id,action,actor,details) values (?,?,?,'GRANTED',?,?::jsonb)",UUID.randomUUID().toString(),consent,notice.get("dataPrincipalId"),actor,repo.json(evidence));
    }
    repo.jdbc().update("update notices set status='completed',consent_status=?,mark_completed_timestamp=current_timestamp,updated_at=current_timestamp where id=?",decision,notice.get("id"));
    audit.enqueue(id,"accepted".equals(decision)?"CONSENT_GRANTED":"CONSENT_DECLINED","accepted".equals(decision)?ids.stream().sorted().toList():List.of());
    return view(id,token);
  }

  public Map<String,Object> decideWithVerifiedGuardian(String id,String token,String decision,List<Integer> selected,String secret,String name,String email,String birth,String relationship,boolean declaration) {
    if(guardianServiceSecret==null || guardianServiceSecret.length()<32 || secret==null
        || !MessageDigest.isEqual(guardianServiceSecret.getBytes(StandardCharsets.UTF_8),secret.getBytes(StandardCharsets.UTF_8)))
      throw new ApiException(HttpStatus.FORBIDDEN,"Invalid guardian service credentials.");
    var notice=authorize(id,token,true);
    if(!"accepted".equals(decision) || !Boolean.TRUE.equals(notice.get("forMinor"))) throw bad("Verified guardian decisions are only available for child consent acceptance.");
    if(name==null || name.trim().length()<2 || name.length()>255 || email==null || email.length()>255 || !email.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")
        || !Set.of("parent","lawful_guardian").contains(relationship==null?"":relationship) || !declaration)
      throw bad("Provide the guardian name, valid email, relationship and declaration.");
    if(isMinor(birthDate(birth))) throw bad("The parent or lawful guardian must be an adult.");
    if(email.trim().equalsIgnoreCase(notice.get("dataPrincipalId").toString())) throw bad("Use the guardian's own email.");
    if(!"pending".equals(notice.get("status"))) return decide(id,token,decision,selected,null);
    var evidence=new LinkedHashMap<String,Object>();
    String reference=UUID.randomUUID().toString();
    evidence.put("reference",reference);evidence.put("name",name.trim());evidence.put("email",email.trim());
    evidence.put("relationship",relationship);evidence.put("mode","ONBOARDING_MAILBOX");
    evidence.put("emailVerified",true);evidence.put("identityVerified",false);
    evidence.put("adultDeclared",true);evidence.put("authorityDeclared",true);evidence.put("recordedAt",Instant.now().toString());
    repo.jdbc().update("delete from notice_metadata where notice_id=? and key='guardian_consent_evidence'",notice.get("id"));
    repo.jdbc().update("insert into notice_metadata(notice_id,key,value,updated_at) values (?,'guardian_consent_evidence',?,current_timestamp)",notice.get("id"),repo.json(evidence));
    return decide(id,token,decision,selected,reference);
  }

  @SuppressWarnings("unchecked")
  private Map<String,Object> authorize(String id,String token,boolean lock) {
    if(id==null || !id.matches("[0-9a-fA-F-]{36}") || token==null || !token.matches("[A-Za-z0-9_-]{43}")) throw unavailable();
    var rows=repo.rows("select * from notices where public_id=?"+(lock?" for update":""),id);
    if(rows.isEmpty()) throw unavailable();
    var notice=rows.get(0);
    if(!(notice.get("noticeConfig") instanceof Map<?,?> config) || !"catalogue_registration".equals(config.get("source"))
        || !(config.get("tokenHash") instanceof String expected) || !MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),hash(token).getBytes(StandardCharsets.UTF_8))) throw unavailable();
    if(notice.get("linkExpiresAt")==null || !Instant.parse(notice.get("linkExpiresAt").toString()).isAfter(Instant.now())) throw new ApiException(HttpStatus.GONE,"This notice has expired. Open a new notice from registration.");
    return notice;
  }

  private Map<String,Object> present(Map<String,Object> notice) {
    var template=repo.rows("select bp.name,bp.code,bp.version,bp.grant_description,bp.legal_documents,bu.name as organization_name from business_processes bp join business_units bu on bu.id=bp.business_unit_id where bp.id=?",notice.get("businessProcessId")).get(0);
    var result=new LinkedHashMap<String,Object>();
    result.put("id",notice.get("publicId"));result.put("status",notice.get("status"));result.put("consentStatus",notice.get("consentStatus"));
    result.put("dataPrincipalId",notice.get("dataPrincipalId"));result.put("template",template);
    result.put("forMinor",notice.get("forMinor"));
    result.put("guardianVerificationMode",guardianDemoEnabled?"DEMO_ONLY":"UNAVAILABLE");
    result.put("activities",rules(notice.get("businessProcessId")).stream().map(rule -> {
      var item=new LinkedHashMap<String,Object>();
      for(String key:List.of("id","name","description","purposeName","mandatory","userAttributeNames","consentDuration")) item.put(key,rule.get(key));
      return item;
    }).toList());return result;
  }
  public Map<String,Object> validateGuardian(String id,String token,String name,String email,String mobile,String birth,String relationship,boolean declaration,String method,String aadhaar,String otp,String demoCode) {
    var notice=authorize(id,token,true);
    if(!Boolean.TRUE.equals(notice.get("forMinor")) || !"pending".equals(notice.get("status"))) throw bad("Guardian validation is only available for a pending child notice.");
    if(!guardianDemoEnabled) throw bad("Demo guardian validation is disabled. Real parent verification must be configured before continuing.");
    if(name==null || name.trim().length()<2 || name.length()>255 || email==null || email.length()>255 || !email.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")
        || !Set.of("parent","lawful_guardian").contains(relationship==null?"":relationship) || !declaration)
      throw bad("Provide the guardian name, valid email, relationship and declaration.");
    String identifier=null;
    boolean otpMethod="phone".equals(method) || "aadhaar".equals(method);
    if("email".equals(method)) {
      // Verify only after all guardian details have passed validation below.
    } else if(otpMethod) {
      if("phone".equals(method) && mobile!=null && mobile.matches("[0-9]{10}")) identifier=mobile;
      else if("aadhaar".equals(method) && aadhaar!=null && aadhaar.matches("[0-9]{12}")) identifier=aadhaar;
      else throw bad("Choose phone verification with 10 digits or Aadhaar verification with 12 digits.");
      if(!"123456".equals(otp)) throw bad("Invalid demo OTP. Enter 123456.");
    } else {
      if(!Set.of("digilocker","epramaan","janparichay","meri_pehchaan","existing_verified_account","authorised_identity_token").contains(method==null?"":method)) throw bad("Choose a supported guardian verification method.");
      if(!"123456".equals(demoCode)) throw bad("Run the selected demo verification before continuing. No real provider is connected.");
    }
    if(isMinor(birthDate(birth))) throw bad("The parent or lawful guardian must be an adult (18 years or older) to give consent for a child.");
    if(email.trim().equalsIgnoreCase(notice.get("dataPrincipalId").toString())) throw bad("Use the guardian's own email, different from the child's identifier.");
    if("email".equals(method)) {
      var verified=repo.rows("select value from notice_metadata where notice_id=? and key='guardian_verified_email'",notice.get("id"));
      if(verified.isEmpty() || !email.trim().equalsIgnoreCase(String.valueOf(verified.get(0).get("value"))))
        guardianEmailOtp.verify(id,email.trim().toLowerCase(Locale.ROOT),otp);
    }
    var evidence=new LinkedHashMap<String,Object>();
    evidence.put("name",name.trim());evidence.put("email",email.trim());evidence.put("relationship",relationship);
    evidence.put("verificationMethod",method);evidence.put("demoOtpVerified",otpMethod);evidence.put("demoVerificationPassed",true);
    if("email".equals(method)) { evidence.put("emailVerified",true); evidence.put("emailVerifiedAt",Instant.now().toString()); }
    if(identifier!=null) evidence.put("maskedIdentifier","*".repeat(identifier.length()-4)+identifier.substring(identifier.length()-4));
    else if(!"email".equals(method)) evidence.put("demoProviderReference","DEMO-"+method+"-"+UUID.randomUUID());
    evidence.put("reference",UUID.randomUUID().toString());evidence.put("mode","DEMO_ONLY");evidence.put("identityVerified",false);
    evidence.put("adultDeclared",true);evidence.put("authorityDeclared",true);evidence.put("recordedAt",Instant.now().toString());
    repo.jdbc().update("delete from notice_metadata where notice_id=? and key='guardian_consent_evidence'",notice.get("id"));
    repo.jdbc().update("insert into notice_metadata(notice_id,key,value,updated_at) values (?,'guardian_consent_evidence',?,current_timestamp)",notice.get("id"),repo.json(evidence));
    audit.enqueue(id,"GUARDIAN_DEMO_VALIDATED",List.of());
    return Map.of("reference",evidence.get("reference"),"mode","DEMO_ONLY","identityVerified",false);
  }

  public Map<String,Object> sendGuardianEmailOtp(String id,String token,String email) {
    var notice=authorize(id,token,true);
    if(!guardianDemoEnabled || !Boolean.TRUE.equals(notice.get("forMinor")) || !"pending".equals(notice.get("status")))
      throw bad("Email verification is only available for a pending child notice with guardian verification enabled.");
    if(email==null || email.length()>255 || !email.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")) throw bad("Enter the parent's valid email address.");
    if(email.trim().equalsIgnoreCase(notice.get("dataPrincipalId").toString())) throw bad("Use the guardian's own email, different from the child's identifier.");
    guardianEmailOtp.send(id,email.trim().toLowerCase(Locale.ROOT));
    repo.jdbc().update("delete from notice_metadata where notice_id=? and key='guardian_verified_email'",notice.get("id"));
    return Map.of("message","OTP sent to the parent's email. Enter it within 5 minutes.");
  }
  public Map<String,Object> verifyGuardianEmailOtp(String id,String token,String email,String otp) {
    var notice=authorize(id,token,true);
    if(!guardianDemoEnabled || !Boolean.TRUE.equals(notice.get("forMinor")) || !"pending".equals(notice.get("status")))
      throw bad("Email verification is only available for a pending child notice.");
    String normalized=email.trim().toLowerCase(Locale.ROOT);
    guardianEmailOtp.verify(id,normalized,otp);
    repo.jdbc().update("delete from notice_metadata where notice_id=? and key='guardian_verified_email'",notice.get("id"));
    repo.jdbc().update("insert into notice_metadata(notice_id,key,value,updated_at) values (?,'guardian_verified_email',?,current_timestamp)",notice.get("id"),normalized);
    return Map.of("emailVerified",true,"message","Email verified successfully.");

  public Map<String,Object> validateMailboxGuardian(String id, String token, String name, String email,
      String birth, String relationship) {
    var notice=authorize(id,token,true);
    if (!Boolean.TRUE.equals(notice.get("forMinor")) || !"pending".equals(notice.get("status"))) throw bad("A pending child notice is required.");
    if (name==null || name.isBlank() || email==null || !email.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")
        || !Set.of("parent","lawful_guardian").contains(relationship) || isMinor(birthDate(birth))) throw bad("Invalid guardian details.");
    var evidence=new LinkedHashMap<String,Object>();
    evidence.put("name",name.trim()); evidence.put("email",email.trim()); evidence.put("relationship",relationship);
    evidence.put("reference",UUID.randomUUID().toString()); evidence.put("mode","MAILBOX_OTP");
    evidence.put("verificationMethod","signed_in_account_and_mailbox_otp"); evidence.put("identityVerified",false);
    evidence.put("authorityDeclared",true); evidence.put("recordedAt",Instant.now().toString());
    repo.jdbc().update("delete from notice_metadata where notice_id=? and key='guardian_consent_evidence'",notice.get("id"));
    repo.jdbc().update("insert into notice_metadata(notice_id,key,value,updated_at) values (?,'guardian_consent_evidence',?,current_timestamp)",notice.get("id"),repo.json(evidence));
    audit.enqueue(id,"GUARDIAN_MAILBOX_VERIFIED",List.of());
    return Map.of("reference",evidence.get("reference"));

  }
  private Map<String,Object> guardianEvidence(Map<String,Object> notice) {
    var rows=repo.rows("select value::jsonb as evidence from notice_metadata where notice_id=? and key='guardian_consent_evidence' order by id desc limit 1",notice.get("id"));
    if(rows.isEmpty() || !(rows.get(0).get("evidence") instanceof Map<?,?> value)) return Map.of();
    var result=new LinkedHashMap<String,Object>();value.forEach((key,item)->result.put(key.toString(),item));return result;
  }
  private LocalDate birthDate(String value) {
    try {
      LocalDate date=LocalDate.parse(value);LocalDate today=LocalDate.now(ZoneId.of("Asia/Kolkata"));
      if(date.getYear()<1900 || date.isAfter(today)) throw new IllegalArgumentException();return date;
    } catch(Exception error) {throw bad("Enter a valid date of birth that is not in the future.");}
  }
  private boolean isMinor(LocalDate birth) {return birth.plusYears(18).isAfter(LocalDate.now(ZoneId.of("Asia/Kolkata")));}
  private List<Map<String,Object>> rules(Object template) {
    return repo.rows("""
        select r.id,r.public_id,r.mandatory,pp.name,pp.description,pp.user_attribute_names,
          cp.name as purpose_name,cp.public_id as purpose_public_id,pp.public_id as processing_public_id,
          bp.public_id as process_public_id,bu.public_id as unit_public_id,m.consent_duration
        from business_process_rules r join processing_purposes pp on pp.id=r.processing_purpose_id
        join consent_purposes cp on cp.id=r.consent_purpose_id
        join business_processes bp on bp.id=r.business_process_id join business_units bu on bu.id=bp.business_unit_id
        join business_processes_to_consent_purposes m on m.business_process_id=bp.id and m.consent_purpose_id=cp.id
        where bp.id=? order by cp.id,r.id
        """,template);
  }
  private List<String> strings(Object value) { return value instanceof List<?> list?list.stream().map(Object::toString).toList():List.of(); }
  private String hash(String value) {
    try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
    catch(NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
  }
  private ApiException bad(String message) { return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,message); }
  private ApiException unavailable() { return new ApiException(HttpStatus.NOT_FOUND,"Notice not found or the notice token is invalid."); }
}
