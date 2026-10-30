package com.identityos.consent_management_service.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.identityos.consent_management_service.web.ApiException;
import java.sql.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Repository;

@Repository
public class ElementRepository {
  public enum Resource {
    BUSINESS_UNITS("business-units", "business_units", "id", "name"),
    ATTRIBUTES("user-attributes", "user_attributes", "id", "name"),
    SUB_PURPOSES("purposes-of-processing", "purposes_of_processing", "id", "name"),
    PURPOSES("consent-purposes", "consent_purposes", "id", "name"),
    PROCESSORS("data-processors", "data_processors", "ou_id", "brand_name");
    public final String route, table, key, label;
    Resource(String route, String table, String key, String label) { this.route=route; this.table=table; this.key=key; this.label=label; }
    public static Resource from(String value) {
      return Arrays.stream(values()).filter(r -> r.route.equals(value)).findFirst()
          .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Unknown repository resource."));
    }
  }
  private final JdbcTemplate jdbc;
  private final ObjectMapper mapper = com.fasterxml.jackson.databind.json.JsonMapper.builder()
      .disable(com.fasterxml.jackson.databind.DeserializationFeature.ACCEPT_FLOAT_AS_INT)
      .disable(com.fasterxml.jackson.databind.MapperFeature.ALLOW_COERCION_OF_SCALARS).build();
  public ElementRepository(JdbcTemplate jdbc) { this.jdbc=jdbc; }
  public JdbcTemplate jdbc() { return jdbc; }
  public record Page(List<Map<String,Object>> items, long total, int offset, int limit) {}
  public Page list(Resource resource, String query, int offset, int limit, String sort, String direction) {
    String order=sort.equals("name")?resource.label:"updated_at";
    String filter=" where lower("+resource.label+") like ?";
    String pattern="%"+query.toLowerCase(Locale.ROOT).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")+"%";
    long total=jdbc.queryForObject("select count(*) from "+resource.table+filter, Long.class, pattern);
    var rows=rows("select * from "+resource.table+filter+" order by "+order+" "+direction+", "+resource.key+" limit ? offset ?", pattern, limit, offset);
    return new Page(rows,total,offset,limit);
  }
  public Map<String,Object> find(Resource resource, Object id, boolean lock) {
    var rows=rows("select * from "+resource.table+" where "+resource.key+" = ?"+(lock?" for update":""), id);
    if (rows.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND,"Record was not found.");
    return rows.get(0);
  }
  public Object key(Resource resource, String id) {
    if (resource==Resource.PROCESSORS) return id;
    try { int number=Integer.parseInt(id); if (number>0) return number; }
    catch (NumberFormatException ignored) {}
    throw new ApiException(HttpStatus.BAD_REQUEST,"A positive numeric identifier is required.");
  }
  public int insert(Resource resource, Map<String,Object> values) {
    String cols=String.join(",", values.keySet());
    String placeholders=String.join(",",values.keySet().stream().map(this::placeholder).toList());
    return jdbc.queryForObject("insert into "+resource.table+" ("+cols+",updated_at) values ("+placeholders+",current_timestamp) returning id",Integer.class,values.values().toArray());
  }
  public void insertProcessor(Map<String,Object> values) {
    jdbc.update("insert into data_processors ("+String.join(",",values.keySet())+",updated_at) values ("+String.join(",",Collections.nCopies(values.size(),"?"))+",current_timestamp)",values.values().toArray());
  }
  public void update(Resource resource, Object id, Map<String,Object> values) {
    var args=new ArrayList<>(values.values()); args.add(id);
    jdbc.update("update "+resource.table+" set "+String.join(",",values.keySet().stream().map(k -> k+"="+placeholder(k)).toList())+", updated_at=current_timestamp where "+resource.key+"=?",args.toArray());
  }
  public boolean exists(Resource resource, String value, Object excluded) {
    String column=resource==Resource.ATTRIBUTES?"name":resource==Resource.PROCESSORS?"ou_id":"code";
    var args=new ArrayList<Object>(); args.add(value);
    String sql="select exists(select 1 from "+resource.table+" where "+(resource==Resource.ATTRIBUTES?"lower("+column+")=lower(?)":column+"=?");
    if (excluded!=null) { sql+=" and "+resource.key+"<>?"; args.add(excluded); }
    return Boolean.TRUE.equals(jdbc.queryForObject(sql+")",Boolean.class,args.toArray()));
  }
  public void delete(Resource resource,Object id) { jdbc.update("delete from "+resource.table+" where "+resource.key+"=?",id); }
  public List<Map<String,Object>> rows(String sql,Object... args) {
    return jdbc.query(sql,(rs,n) -> {
      Map<String,Object> row=new LinkedHashMap<>();
      var meta=rs.getMetaData();
      for(int i=1;i<=meta.getColumnCount();i++) {
        Object value=rs.getObject(i);
        if(value instanceof java.sql.Array array) { try { value=Arrays.asList((Object[])array.getArray()); } finally { array.free(); } }
        else if(meta.getColumnType(i)==Types.OTHER && value!=null && Set.of("json","jsonb").contains(meta.getColumnTypeName(i))) {
          try { value=mapper.readValue(value.toString(),Object.class); }
          catch(Exception e) { throw new SQLException("Invalid stored JSON",e); }
        } else if(value instanceof Timestamp time) value="timestamp".equals(meta.getColumnTypeName(i))
            ? rs.getObject(i,java.time.LocalDateTime.class).toInstant(java.time.ZoneOffset.UTC).toString()
            : time.toInstant().toString();
        row.put(camel(meta.getColumnLabel(i)),value);
      }
      return row;
    },args);
  }
  public String json(Object value) {
    try { return mapper.writeValueAsString(value==null?Map.of():value); }
    catch(Exception e) { throw new ApiException(HttpStatus.BAD_REQUEST,"Invalid JSON field."); }
  }
  public SqlArrayValue array(List<String> values) { return new SqlArrayValue("text",values.toArray()); }
  public <T> T bind(Map<String,Object> body, Class<T> type) {
    try { return mapper.convertValue(body,type); }
    catch(IllegalArgumentException e) { throw new ApiException(HttpStatus.BAD_REQUEST,"Invalid or unknown repository field."); }
  }
  private String placeholder(String column) { return column.equals("translations")?"?::jsonb":"?"; }
  private String camel(String value) { var b=new StringBuilder(); boolean upper=false; for(char c:value.toCharArray()) { if(c=='_')upper=true; else {b.append(upper?Character.toUpperCase(c):c);upper=false;} } return b.toString(); }
}
