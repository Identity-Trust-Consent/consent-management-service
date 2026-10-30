package com.identityos.consent_management_service.service;

import com.identityos.consent_management_service.repository.ElementRepository;
import com.identityos.consent_management_service.repository.NoticeTemplateRepository;
import com.identityos.consent_management_service.web.ApiException;
import java.time.*;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read models for the CMP notice-based history and notice-details screens. */
@Service
@Transactional(readOnly = true)
public class ConsentRecordsService {
  private static final String NOTICE_FROM = " from notices n join business_processes bp on bp.id=n.business_process_id join business_units bu on bu.id=bp.business_unit_id ";
  private static final String NOTICE_COLUMNS = "n.*, n.inserted_at as created_at, coalesce(n.consent_status,'pending') as effective_consent_status, bp.name as business_process_name, bp.code as business_process_code, bp.version as business_process_version, bu.name as business_unit_name";
  private static final String CONSENT_FROM = " from consents c join business_processes bp on bp.public_id=c.business_process_id join consent_purposes cp on cp.public_id=c.consent_purpose_id join processing_purposes pp on pp.public_id=c.processing_purpose_id ";
  private static final String CONSENT_COLUMNS = "c.*, bp.name as business_process_name, bp.code as business_process_code, bp.version as business_process_version, cp.name as consent_purpose_name, pp.name as processing_purpose_name";
  // request_id is not a notice ID in CMP. Link only the same principal, reference and exact process version.
  private static final String ASSOCIATION = " c.data_principal_id=? and c.business_process_id=? and c.reference_id=? ";
  private final ElementRepository repo;
  private final NoticeTemplateRepository templates;
  public ConsentRecordsService(ElementRepository repo, NoticeTemplateRepository templates) { this.repo=repo; this.templates=templates; }

  public record Filters(String searchType, String q, String startDate, String endDate,
      List<String> businessProcessCodes, List<String> noticeStatus, List<String> consentStatus,
      String view, String sort, String direction, int offset, int limit) {}

  public Map<String,Object> list(Filters filters) {
    pagination(filters.offset(), filters.limit());
    String searchColumn=switch(filters.searchType()) {
      case "reference_id" -> "n.reference_id";
      case "data_principal_id" -> "n.data_principal_id";
      case "notice_id" -> "n.public_id";
      default -> throw bad("Search type must be reference_id, data_principal_id or notice_id.");
    };
    String sort=switch(filters.sort()) {
      case "createdAt" -> "n.inserted_at";
      case "updatedAt" -> "n.updated_at";
      case "linkExpiresAt" -> "n.link_expires_at";
      default -> throw bad("Unsupported sort order.");
    };
    if(!Set.of("asc","desc").contains(filters.direction())) throw bad("Unsupported sort direction.");
    var args=new ArrayList<Object>();
    var where=new StringBuilder(" where true ");
    if(filters.q().length()>10000) throw bad("Search query is too long.");
    if(!filters.q().isBlank()) any(where,args,searchColumn,Arrays.asList(filters.q().split(",",-1)));
    LocalDate start=date(filters.startDate()), end=date(filters.endDate());
    if(start!=null && end!=null && end.isBefore(start)) throw bad("End date must be on or after start date.");
    ZoneId zone=ZoneId.of("Asia/Kolkata");
    if(start!=null) { where.append(" and n.inserted_at>=? ");args.add(start.atStartOfDay(zone).toOffsetDateTime()); }
    if(end!=null) { where.append(" and n.inserted_at<? ");args.add(end.plusDays(1).atStartOfDay(zone).toOffsetDateTime()); }
    any(where,args,"bp.code",filters.businessProcessCodes());
    any(where,args,"n.status",filters.noticeStatus());
    any(where,args,"coalesce(n.consent_status,'pending')",filters.consentStatus());
    String undecided=" (n.consent_status is null or n.consent_status not in ('accepted','rejected')) ";
    switch(filters.view()) {
      case "all" -> {}
      case "accepted", "rejected" -> {where.append(" and n.consent_status=? ");args.add(filters.view());}
      case "pending" -> where.append(" and n.status='pending' and ").append(undecided);
      case "other" -> where.append(" and n.status<>'pending' and ").append(undecided);
      default -> throw bad("Unsupported notice view.");
    }
    String from=NOTICE_FROM+where;
    var summary=repo.rows("select count(*) as total, count(*) filter (where n.consent_status='accepted') as accepted, count(*) filter (where n.consent_status='rejected') as rejected, count(*) filter (where n.status='pending' and "+undecided+") as pending, count(*) filter (where n.status<>'pending' and "+undecided+") as other"+from,args.toArray()).get(0);
    var pageArgs=new ArrayList<>(args);pageArgs.add(filters.limit());pageArgs.add(filters.offset());
    var rows=repo.rows("select "+NOTICE_COLUMNS+from+" order by "+sort+" "+filters.direction()+" nulls last,n.id desc limit ? offset ?",pageArgs.toArray());
    // List pages never need submitted personal data or notice configuration blobs.
    rows.forEach(row -> {row.remove("dataPrincipalSubmittedData");row.remove("noticeConfig");});
    var result=page(rows,((Number)summary.get("total")).longValue(),filters.offset(),filters.limit());
    result.put("summary",summary);
    return result;
  }

  public Map<String,Object> options() {
    var processes=repo.rows("select distinct on (code) name,code from business_processes order by code,version desc");
    return Map.of("businessProcesses",processes,
      "noticeStatuses",repo.jdbc().queryForList("select distinct status from notices order by status",String.class),
      "consentStatuses",repo.jdbc().queryForList("select distinct coalesce(consent_status,'pending') from notices order by 1",String.class));
  }

  public Map<String,Object> notice(String publicId) {
    identifier(publicId);
    var rows=repo.rows("select "+NOTICE_COLUMNS+NOTICE_FROM+" where n.public_id=?",publicId);
    if(rows.isEmpty()) throw missing("Notice");
    var row=rows.get(0);
    row.put("metadata",repo.rows("select key,value from notice_metadata where notice_id=? order by id",row.get("id")));
    row.put("businessProcess",templates.find(((Number)row.get("businessProcessId")).intValue()));
    row.put("consentAssociationAvailable",row.get("referenceId")!=null);
    return row;
  }

  public Map<String,Object> noticeConsents(String publicId,int offset,int limit) {
    pagination(offset,limit);
    var notice=noticeIdentity(publicId);
    // CMP can generate an unrelated fallback reference for null-reference notices; do not guess a match.
    if(notice.get("referenceId")==null) return page(List.of(),0,offset,limit);
    Object[] match={notice.get("dataPrincipalId"),notice.get("processPublicId"),notice.get("referenceId")};
    long count=repo.jdbc().queryForObject("select count(*) from consents c where "+ASSOCIATION,Long.class,match);
    var args=new ArrayList<>(Arrays.asList(match));args.add(limit);args.add(offset);
    return page(repo.rows("select "+CONSENT_COLUMNS+CONSENT_FROM+" where "+ASSOCIATION+" order by c.inserted_at desc,c.id desc limit ? offset ?",args.toArray()),count,offset,limit);
  }

  public Map<String,Object> consent(String publicId) {
    identifier(publicId);
    var rows=repo.rows("select "+CONSENT_COLUMNS+CONSENT_FROM+" where c.public_id=?",publicId);
    if(rows.isEmpty()) throw missing("Consent");
    return rows.get(0);
  }

  public Map<String,Object> events(String publicId,int offset,int limit) {
    pagination(offset,limit);consent(publicId);
    long total=repo.jdbc().queryForObject("select count(*) from consent_audit_trail where consent_id=?",Long.class,publicId);
    return page(repo.rows("select public_id,consent_id,data_principal_id,action::text,actor,timestamp,details from consent_audit_trail where consent_id=? order by timestamp desc,id desc limit ? offset ?",publicId,limit,offset),total,offset,limit);
  }

  private Map<String,Object> noticeIdentity(String id) {
    identifier(id);
    var rows=repo.rows("select n.data_principal_id,n.reference_id,bp.public_id as process_public_id"+NOTICE_FROM+" where n.public_id=?",id);
    if(rows.isEmpty()) throw missing("Notice");
    return rows.get(0);
  }
  private void any(StringBuilder where,List<Object> args,String column,List<String> input) {
    if(input==null || input.isEmpty()) return;
    if(input.size()>100) throw bad("Use at most 100 values per filter.");
    var values=input.stream().map(String::trim).filter(s -> !s.isEmpty()).distinct().toList();
    if(values.isEmpty() || values.stream().anyMatch(s -> s.length()>255)) throw bad("Filter values must contain between 1 and 255 characters.");
    where.append(" and ").append(column).append("=any(?) ");args.add(repo.array(values));
  }
  private LocalDate date(String value) {
    if(value==null || value.isBlank()) return null;
    try {var date=LocalDate.parse(value);if(date.getYear()<1900 || date.getYear()>9998) throw bad("Date is out of range.");return date;}
    catch(DateTimeParseException error) {throw bad("Dates must use YYYY-MM-DD.");}
  }
  private void identifier(String value) {
    try {if(value.length()!=36) throw new IllegalArgumentException();UUID.fromString(value);}
    catch(IllegalArgumentException error) {throw bad("A valid public UUID is required.");}
  }
  private void pagination(int offset,int limit) { if(offset<0 || limit<1 || limit>100) throw bad("offset must be nonnegative; limit must be between 1 and 100."); }
  private Map<String,Object> page(List<Map<String,Object>> rows,long total,int offset,int limit) {
    var result=new LinkedHashMap<String,Object>();result.put("items",rows);result.put("total",total);result.put("offset",offset);result.put("limit",limit);return result;
  }
  private ApiException bad(String message) {return new ApiException(HttpStatus.BAD_REQUEST,message);}
  private ApiException missing(String name) {return new ApiException(HttpStatus.NOT_FOUND,name+" was not found.");}
}
