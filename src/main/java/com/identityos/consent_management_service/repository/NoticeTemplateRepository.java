package com.identityos.consent_management_service.repository;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.identityos.consent_management_service.dto.CreateNoticeTemplateRequest;
import com.identityos.consent_management_service.dto.NoticeTemplateResponse;
import com.identityos.consent_management_service.dto.NoticeTemplateResponse.*;
import com.identityos.consent_management_service.web.ApiException;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Repository;

@Repository
public class NoticeTemplateRepository {
  private final JdbcTemplate jdbc;
  private final ObjectMapper json = new ObjectMapper();

  public NoticeTemplateRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

  public void requireActiveBusinessUnit(int id) {
    var rows = jdbc.queryForList("select active from business_units where id = ? for share", id);
    if (rows.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND, "Business unit was not found.");
    if (!Boolean.TRUE.equals(rows.get(0).get("active"))) invalid("Business unit is inactive.");
  }

  public void requirePublishedConsentPurpose(int id) {
    var rows = jdbc.queryForList("select status from consent_purposes where id = ? for share", id);
    if (rows.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND, "Consent purpose " + id + " was not found.");
    if (!"published".equals(rows.get(0).get("status"))) invalid("Consent purpose " + id + " must be published.");
  }

  public void requireProcessingPurpose(int id, int consentPurposeId) {
    var rows = jdbc.queryForList("select consent_purpose_id, status from processing_purposes where id = ? for share", id);
    if (rows.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND, "Processing purpose " + id + " was not found.");
    var row = rows.get(0);
    if (((Number) row.get("consent_purpose_id")).intValue() != consentPurposeId) invalid("Processing purpose " + id + " does not belong to the selected consent purpose.");
    if (!"published".equals(row.get("status"))) invalid("Processing purpose " + id + " must be published.");
  }

  public boolean codeExists(String code) {
    return Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from business_processes where code = ?)", Boolean.class, code));
  }

  public int insert(CreateNoticeTemplateRequest request, String actor, List<String> languages) {
    return jdbc.queryForObject("""
        insert into business_processes
          (public_id, name, code, version, status, business_unit_id, grant_description,
           revoke_description, reconsent_description, template, default_language,
           supported_languages, translations, legal_documents, creation_type, created_by, published_at, updated_at)
        values (?, ?, ?, 1, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?,
                case when ? = 'published' then current_timestamp else null end, current_timestamp)
        returning id
        """, Integer.class,
        UUID.randomUUID().toString(), request.name(), request.code(),
        value(request.status(), "draft"), request.businessUnitId(), request.grantDescription(),
        nullable(request.revokeDescription()), nullable(request.reconsentDescription()),
        value(request.template(), "default"), value(request.defaultLanguage(), "en"),
        new SqlArrayValue("text", languages.toArray()), encode(request.translations()),
        encode(request.legalDocuments()), value(request.creationType(), "manual"), actor,
        value(request.status(), "draft"));
  }

  public void insertPurpose(int templateId, int purposeId, BigDecimal hours) {
    jdbc.update("insert into business_processes_to_consent_purposes (business_process_id, consent_purpose_id, consent_duration, updated_at) values (?, ?, ?, current_timestamp)", templateId, purposeId, hours);
  }

  public void insertRule(int templateId, int purposeId, CreateNoticeTemplateRequest.ProcessingRule rule, String actor, Integer retentionHours) {
    jdbc.update("""
        insert into business_process_rules
          (public_id, business_process_id, consent_purpose_id, processing_purpose_id,
           mandatory, reconsentable_by_principal, revocable_by_principal, retention_duration, created_by, updated_at)
        values (?, ?, ?, ?, ?, ?, ?, ?, ?, current_timestamp)
        """, UUID.randomUUID().toString(), templateId, purposeId, rule.processingPurposeId(),
        rule.isMandatory(), rule.isReconsentable(), rule.isRevocable(), retentionHours, actor);
  }

  public NoticeTemplateResponse find(int id) {
    var purposes = jdbc.query("""
        select consent_purpose_id, consent_duration from business_processes_to_consent_purposes
        where business_process_id = ? order by id
        """, (rs, row) -> new ConsentPurposeResponse(rs.getInt("consent_purpose_id"), rs.getBigDecimal("consent_duration"), rules(id, rs.getInt("consent_purpose_id"))), id);
    var results = jdbc.query("select * from business_processes where id = ?", (rs, row) -> new NoticeTemplateResponse(
        rs.getInt("id"), rs.getString("public_id"), rs.getString("name"), rs.getString("code"),
        rs.getInt("version"), rs.getString("status"), rs.getInt("business_unit_id"),
        rs.getString("grant_description"), rs.getString("revoke_description"), rs.getString("reconsent_description"),
        rs.getString("template"), rs.getString("default_language"), languages(rs),
        decode(rs.getString("translations"), new TypeReference<Map<String, Object>>() {}),
        decode(rs.getString("legal_documents"), new TypeReference<Map<String, String>>() {}),
        rs.getString("creation_type"), rs.getString("created_by"),
        timestamp(rs, "published_at"), timestamp(rs, "created_at"),
        timestamp(rs, "updated_at"), purposes), id);
    if (results.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND, "Notice template was not found.");
    return results.get(0);
  }

  public Object list(int offset,int limit,String q,String sort,String direction) {
    if(offset<0 || limit<1 || limit>1000) throw new ApiException(HttpStatus.BAD_REQUEST,"Invalid pagination.");
    if(!Set.of("name","updatedAt").contains(sort) || !Set.of("asc","desc").contains(direction)) throw new ApiException(HttpStatus.BAD_REQUEST,"Unsupported sort order.");
    String order=sort.equals("name")?"name":"updated_at";
    String pattern="%"+q.toLowerCase(Locale.ROOT).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")+"%";
    var ids=jdbc.queryForList("select id from business_processes where lower(name) like ? order by "+order+" "+direction+",id desc limit ? offset ?",Integer.class,pattern,limit,offset);
    return Map.of("items",ids.stream().map(this::find).toList(),"total",jdbc.queryForObject("select count(*) from business_processes where lower(name) like ?",Long.class,pattern),"offset",offset,"limit",limit);
  }

  private List<ProcessingRuleResponse> rules(int templateId, int purposeId) {
    return jdbc.query("select * from business_process_rules where business_process_id = ? and consent_purpose_id = ? order by id",
        (rs, row) -> new ProcessingRuleResponse(rs.getInt("id"), rs.getString("public_id"), rs.getInt("processing_purpose_id"),
            rs.getBoolean("mandatory"), rs.getBoolean("reconsentable_by_principal"), rs.getBoolean("revocable_by_principal"), rs.getBigDecimal("retention_duration")), templateId, purposeId);
  }

  private OffsetDateTime timestamp(ResultSet rs, String column) throws SQLException {
    // Prisma stores UTC timestamps without a zone; dedicated databases may use timestamptz.
    if ("timestamptz".equals(rs.getMetaData().getColumnTypeName(rs.findColumn(column))))
      return rs.getObject(column, OffsetDateTime.class);
    LocalDateTime value = rs.getObject(column, LocalDateTime.class);
    return value == null ? null : value.atOffset(ZoneOffset.UTC);
  }

  private List<String> languages(ResultSet rs) throws SQLException {
    var array = rs.getArray("supported_languages");
    try { return List.of((String[]) array.getArray()); }
    finally { array.free(); }
  }

  private String encode(Object value) {
    try { return json.writeValueAsString(value == null ? Map.of() : value); }
    catch (Exception exception) { throw new ApiException(HttpStatus.BAD_REQUEST, "Invalid JSON content."); }
  }

  private <T> T decode(String value, TypeReference<T> type) {
    try { return json.readValue(value, type); }
    catch (Exception exception) { throw new IllegalStateException("Unable to read stored template JSON", exception); }
  }

  private void invalid(String message) { throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, message); }
  private String value(String input, String fallback) { return input == null ? fallback : input; }
  private String nullable(String input) { return input == null || input.isBlank() ? null : input; }
}
