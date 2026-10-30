package com.identityos.consent_management_service.service;

import com.identityos.consent_management_service.dto.RepositoryRequests.*;
import com.identityos.consent_management_service.repository.ElementRepository;
import com.identityos.consent_management_service.repository.ElementRepository.Resource;
import com.identityos.consent_management_service.web.ApiException;
import jakarta.validation.Validator;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ElementRepositoryService {
  private static final Set<String> LANGUAGES=Set.of("en","as","bn","brx","doi","gu","hi","kn","ks","kok","mai","ml","mni","mr","ne","or","pa","sa","sat","sd","ta","te","ur");
  private final ElementRepository repo;
  private final Validator validator;
  public ElementRepositoryService(ElementRepository repo,Validator validator) { this.repo=repo; this.validator=validator; }

  @Transactional(readOnly=true)
  public Object list(String resource,String query,int offset,int limit,String sort,String direction) {
    if(offset<0 || limit<1 || limit>1000) bad("offset must be nonnegative; limit must be between 1 and 1000.");
    if(!Set.of("name","updatedAt").contains(sort) || !Set.of("asc","desc").contains(direction)) bad("Unsupported sort order.");
    return repo.list(Resource.from(resource),query,offset,limit,sort,direction);
  }
  @Transactional(readOnly=true)
  public Map<String,Object> check(String resource,String value,String exclude) {
    var type=Resource.from(resource);
    return Map.of("exists",repo.exists(type,value,exclude==null?null:repo.key(type,exclude)));
  }
  @Transactional(readOnly=true)
  public Map<String,Object> latestVersion(String code) {
    return Map.of("version",repo.jdbc().queryForObject("select coalesce(max(version),0) from consent_purposes where code=?",Integer.class,code));
  }
  @Transactional(readOnly=true)
  public List<Map<String,Object>> affected(int id) {
    repo.find(Resource.PURPOSES,id,false);
    return repo.rows("select bp.id,bp.name,bp.code,bp.version,bp.status from business_processes bp join business_processes_to_consent_purposes j on j.business_process_id=bp.id where j.consent_purpose_id=? and bp.status='published' order by bp.code,bp.version",id);
  }
  @Transactional(readOnly=true)
  public Map<String,Object> find(String resource,String id) {
    Resource type=Resource.from(resource);
    var result=repo.find(type,repo.key(type,id),false);
    if(type==Resource.PURPOSES) {
      var children=repo.rows("select * from processing_purposes where consent_purpose_id=? order by id",repo.key(type,id));
      for(var child:children) child.put("dataProcessors",repo.rows("select m.*, p.legal_name,p.brand_name from processing_purpose_to_data_processors m join data_processors p on p.ou_id=m.data_processor_id where m.processing_purpose_id=? order by m.id",child.get("id")));
      result.put("processingPurposes",children);
    }
    return result;
  }

  @Transactional
  public Map<String,Object> save(String resource,String id,Map<String,Object> body,String actor) {
    Resource type=Resource.from(resource);
    Object key=id==null?null:repo.key(type,id);
    var old=key==null?null:repo.find(type,key,true);
    Map<String,Object> values=new LinkedHashMap<>();
    switch(type) {
      case BUSINESS_UNITS -> {
        var data=bind(body,BusinessUnit.class);
        unique(type,data.code(),key);
        values.put("name",data.name()); values.put("code",data.code());
        values.put("active",data.active()==null?(old==null?true:old.get("active")):data.active());
      }
      case ATTRIBUTES -> {
        var data=bind(body,Attribute.class);
        unique(type,data.name(),key);
        if(old!=null && !old.get("name").equals(data.name()) && attributeUsed(old.get("name").toString())) conflict("This attribute is used by a purpose; its name cannot be changed. Create a new attribute instead.");
        values.put("name",data.name()); values.put("pii",data.pii());
        values.put("supported_languages",repo.array(languages(data.supportedLanguages(),data.translations())));
        values.put("translations",repo.json(data.translations()));
      }
      case SUB_PURPOSES -> {
        var data=bind(body,SubPurpose.class);
        unique(type,data.code(),key);
        values.put("name",data.name()); values.put("code",data.code()); values.put("description",data.description());
      }
      case PROCESSORS -> {
        var data=bind(body,Processor.class);
        if(key!=null && !key.equals(data.ouId())) invalid("An existing processor's OU ID cannot be changed.");
        unique(type,data.ouId(),key);
        values.put("legal_name",data.legalName()); values.put("brand_name",data.brandName());
        values.put("cin",data.cin()); values.put("industry",data.industry()); values.put("active",data.active());
        if(key==null) {values.put("ou_id",data.ouId());repo.insertProcessor(values);key=data.ouId();}
        else repo.update(type,key,values);
        return repo.find(type,key,false);
      }
      case PURPOSES -> { return savePurpose(key==null?null:(Integer)key,bind(body,Purpose.class),actor); }
    }
    if(key==null) {
      if(type==Resource.BUSINESS_UNITS) values.put("public_id",UUID.randomUUID().toString());
      key=repo.insert(type,values);
    } else repo.update(type,key,values);
    return repo.find(type,key,false);
  }

  @Transactional
  public void delete(String resource,String id) {
    Resource type=Resource.from(resource); Object key=repo.key(type,id);
    var old=repo.find(type,key,true);
    if(type==Resource.ATTRIBUTES && attributeUsed(old.get("name").toString())) conflict("This attribute is referenced by a purpose or processor mapping.");
    if(type==Resource.PURPOSES) {
      if(Boolean.TRUE.equals(repo.jdbc().queryForObject("select exists(select 1 from business_processes_to_consent_purposes where consent_purpose_id=?)",Boolean.class,key))) conflict("This purpose is used by a notice template. Existing template versions must be preserved.");
      repo.jdbc().update("delete from processing_purpose_to_data_processors where processing_purpose_id in (select id from processing_purposes where consent_purpose_id=?)",key);
      repo.jdbc().update("delete from processing_purposes where consent_purpose_id=?",key);
    }
    repo.delete(type,key);
  }

  private Map<String,Object> savePurpose(Integer id,Purpose data,String actor) {
    repo.jdbc().queryForObject("select pg_advisory_xact_lock(hashtextextended(?,0))",Object.class,"consent-purpose:"+data.code());
    Map<String,Object> old=id==null?null:find("consent-purposes",id.toString());
    if(old==null) unique(Resource.PURPOSES,data.code(),null);
    else if(!old.get("code").equals(data.code())) invalid("The code of an existing purpose cannot be changed.");
    var children=data.processingPurposes()==null?List.<ProcessingPurpose>of():data.processingPurposes();
    if("published".equals(data.status()) && children.isEmpty()) invalid("A published purpose requires at least one processing activity.");
    var languages=languages(data.supportedLanguages(),data.translations());
    var oldChildren=old==null?List.<Map<String,Object>>of():children(old);
    Set<Integer> seenIds=new HashSet<>(),categories=new HashSet<>();
    for(var child:children) {
      if(!categories.add(child.purposeOfProcessingId())) invalid("Each purpose sub master can appear only once in a purpose.");
      repo.find(Resource.SUB_PURPOSES,child.purposeOfProcessingId(),false);
      if(child.id()!=null && (!seenIds.add(child.id()) || oldChildren.stream().noneMatch(row -> row.get("id").equals(child.id())))) invalid("Processing activity ID does not belong to this purpose.");
      validateAttributes(child.userAttributeNames()); languages(null,child.translations());
      Set<String> processors=new HashSet<>();
      for(var mapping:maps(child)) {
        if(!processors.add(mapping.dataProcessorId())) invalid("A processor can appear only once per processing activity.");
        var processor=repo.find(Resource.PROCESSORS,mapping.dataProcessorId(),false);
        if(!Boolean.TRUE.equals(processor.get("active"))) invalid("Selected processor is inactive.");
        if(!child.userAttributeNames().containsAll(mapping.userAttributeNames())) invalid("Processor attributes must be a subset of the processing activity's attributes.");
        validateAttributes(mapping.userAttributeNames());
      }
    }
    boolean structural=old!=null && structuralChange(oldChildren,children);
    boolean newVersion=old!=null && "published".equals(old.get("status")) && (structural || "draft".equals(data.status()));
    var targets=data.propagateToBPIds()==null?List.<Integer>of():data.propagateToBPIds();
    if(!targets.isEmpty() && (!newVersion || !"published".equals(data.status()))) invalid("Template propagation requires a newly published purpose version.");
    var eligible=id==null?List.<Map<String,Object>>of():affected(id);
    if(new HashSet<>(targets).size()!=targets.size() || targets.stream().anyMatch(target -> eligible.stream().noneMatch(row -> row.get("id").equals(target)))) invalid("Propagation targets must be published templates using the previous purpose version.");
    Map<String,Object> values=new LinkedHashMap<>();
    values.put("name",data.name()); values.put("code",data.code());values.put("description",data.description());
    values.put("status",data.status());values.put("supported_languages",repo.array(languages));values.put("translations",repo.json(data.translations()));
    values.put("published_at","published".equals(data.status())?new java.sql.Timestamp(System.currentTimeMillis()):null);
    Integer savedId=id;
    if(old==null || newVersion) {
      int version=repo.jdbc().queryForObject("select coalesce(max(version),0)+1 from consent_purposes where code=?",Integer.class,data.code());
      values.put("version",version); values.put("public_id",UUID.randomUUID().toString()); values.put("created_by",actor);
      savedId=repo.insert(Resource.PURPOSES,values);
    } else repo.update(Resource.PURPOSES,id,values);

    if(!newVersion && old!=null) for(var child:oldChildren) {
      if(children.stream().noneMatch(current -> child.get("id").equals(current.id()))) {
        repo.jdbc().update("delete from processing_purpose_to_data_processors where processing_purpose_id=?",child.get("id"));
        repo.jdbc().update("delete from processing_purposes where id=?",child.get("id"));
      }
    }
    for(var child:children) saveProcessing(savedId,child,newVersion,actor,data.status(),languages);
    List<Map<String,Object>> propagated=new ArrayList<>();
    for(int target:targets) propagated.add(propagate(target,id,savedId,actor));
    var saved=find("consent-purposes",savedId.toString());
    saved.put("isNewVersion",newVersion);saved.put("propagatedTemplates",propagated);
    return saved;
  }

  private void saveProcessing(int purposeId,ProcessingPurpose child,boolean newVersion,String actor,String status,List<String> parentLanguages) {
    Integer childId=newVersion?null:child.id();
    var translations=child.translations()==null?Map.<String,Object>of():child.translations();
    Set<String> langs=new LinkedHashSet<>(parentLanguages);langs.addAll(translations.keySet());
    if(childId==null) childId=repo.jdbc().queryForObject("""
        insert into processing_purposes(public_id,name,status,consent_purpose_id,purpose_of_processing_id,
          description,user_attribute_names,supported_languages,translations,created_by,updated_at)
        values (?,?,?,?,?,?,?,?,?::jsonb,?,current_timestamp) returning id
        """,Integer.class,UUID.randomUUID().toString(),child.name(),status,purposeId,child.purposeOfProcessingId(),child.description(),repo.array(child.userAttributeNames()),repo.array(List.copyOf(langs)),repo.json(translations),actor);
    else repo.jdbc().update("""
        update processing_purposes set name=?,status=?,purpose_of_processing_id=?,description=?,
          user_attribute_names=?,supported_languages=?,translations=?::jsonb,updated_at=current_timestamp where id=? and consent_purpose_id=?
        """,child.name(),status,child.purposeOfProcessingId(),child.description(),repo.array(child.userAttributeNames()),repo.array(List.copyOf(langs)),repo.json(translations),childId,purposeId);
    repo.jdbc().update("delete from processing_purpose_to_data_processors where processing_purpose_id=?",childId);
    for(var mapping:maps(child)) repo.jdbc().update("""
        insert into processing_purpose_to_data_processors(processing_purpose_id,data_processor_id,status,user_attribute_names,created_by,updated_at)
        values (?,?,?,?,?,current_timestamp)
        """,childId,mapping.dataProcessorId(),status,repo.array(mapping.userAttributeNames()),actor);
  }

  private Map<String,Object> propagate(int templateId,int oldPurpose,int newPurpose,String actor) {
    var source=repo.rows("select * from business_processes where id=? for update",templateId).get(0);
    repo.jdbc().queryForObject("select pg_advisory_xact_lock(hashtextextended(?,0))",Object.class,"business-process:"+source.get("code"));
    int newId=repo.jdbc().queryForObject("""
        insert into business_processes(public_id,name,code,version,status,grant_description,revoke_description,
          reconsent_description,default_language,supported_languages,translations,legal_documents,creation_type,
          created_by,published_at,business_unit_id,template,updated_at)
        select ?,name,code,(select max(version)+1 from business_processes where code=bp.code),'published',
          grant_description,revoke_description,reconsent_description,default_language,supported_languages,
          translations,legal_documents,creation_type,?,current_timestamp,business_unit_id,template,current_timestamp
        from business_processes bp where bp.id=? returning id
        """,Integer.class,UUID.randomUUID().toString(),actor,templateId);
    repo.jdbc().update("""
        insert into business_processes_to_consent_purposes(business_process_id,consent_purpose_id,consent_duration,updated_at)
        select ?,case when consent_purpose_id=? then ? else consent_purpose_id end,consent_duration,current_timestamp
        from business_processes_to_consent_purposes where business_process_id=?
        """,newId,oldPurpose,newPurpose,templateId);
    repo.jdbc().update("""
        insert into business_process_rules(public_id,business_process_id,consent_purpose_id,processing_purpose_id,
          mandatory,reconsentable_by_principal,revocable_by_principal,retention_duration,created_by,updated_at)
        select gen_random_uuid()::text,?,j.consent_purpose_id,pp.id,coalesce(r.mandatory,false),
          coalesce(r.reconsentable_by_principal,false),coalesce(r.revocable_by_principal,false),r.retention_duration,?,current_timestamp
        from business_processes_to_consent_purposes j
        join processing_purposes pp on pp.consent_purpose_id=j.consent_purpose_id
        left join processing_purposes oldpp on oldpp.consent_purpose_id=case when j.consent_purpose_id=? then ? else j.consent_purpose_id end
          and oldpp.purpose_of_processing_id=pp.purpose_of_processing_id
        left join business_process_rules r on r.business_process_id=? and r.processing_purpose_id=oldpp.id
        where j.business_process_id=?
        """,newId,actor,newPurpose,oldPurpose,templateId,newId);
    return repo.rows("select id,code,version from business_processes where id=?",newId).get(0);
  }

  private boolean structuralChange(List<Map<String,Object>> old,List<ProcessingPurpose> current) {
    if(old.size()!=current.size()) return true;
    for(var child:current) {
      var baseline=old.stream().filter(row -> row.get("id").equals(child.id())).findFirst();
      if(baseline.isEmpty()) return true;
      var row=baseline.get();
      if(!Objects.equals(row.get("name"),child.name()) || !Objects.equals(row.get("description"),child.description())
          || !Objects.equals(row.get("purposeOfProcessingId"),child.purposeOfProcessingId())
          || !new HashSet<>((List<?>)row.get("userAttributeNames")).equals(new HashSet<>(child.userAttributeNames()))) return true;
    }
    return false;
  }
  @SuppressWarnings("unchecked") private List<Map<String,Object>> children(Map<String,Object> purpose) { return (List<Map<String,Object>>)purpose.get("processingPurposes"); }
  private List<ProcessorMapping> maps(ProcessingPurpose child) { return child.dataProcessors()==null?List.of():child.dataProcessors(); }
  private List<String> languages(List<String> requested,Map<String,Object> translations) {
    Set<String> languages=new LinkedHashSet<>(requested==null?List.of("en"):requested);
    if(requested==null && translations!=null) languages.addAll(translations.keySet());
    if(languages.isEmpty() || !LANGUAGES.containsAll(languages)) invalid("Use valid CMP language codes.");
    if(translations!=null) translations.forEach((key,value) -> {if(!languages.contains(key) || !(value instanceof Map)) invalid("Translations must be language-keyed objects included in supportedLanguages.");});
    return List.copyOf(languages);
  }
  private void validateAttributes(List<String> names) {
    if(new HashSet<>(names).size()!=names.size()) invalid("Duplicate data attribute selection.");
    int found=repo.jdbc().queryForObject("select count(*) from user_attributes where name=any(?)",Integer.class,repo.array(names));
    if(found!=names.size()) invalid("Every selected data attribute must exist in the repository.");
  }
  private boolean attributeUsed(String name) {
    return Boolean.TRUE.equals(repo.jdbc().queryForObject("select exists(select 1 from processing_purposes where ?=any(user_attribute_names)) or exists(select 1 from processing_purpose_to_data_processors where ?=any(user_attribute_names))",Boolean.class,name,name));
  }
  private void unique(Resource resource,String value,Object excluded) { if(repo.exists(resource,value,excluded)) conflict("This "+(resource==Resource.ATTRIBUTES?"attribute name":"code/identifier")+" already exists."); }
  private <T> T bind(Map<String,Object> body,Class<T> type) {
    T data=repo.bind(body,type);
    var errors=validator.validate(data);
    if(!errors.isEmpty()) bad(errors.stream().map(error -> error.getPropertyPath()+": "+error.getMessage()).sorted().reduce((a,b)->a+"; "+b).orElse("Invalid fields."));
    return data;
  }
  private static void bad(String message) { throw new ApiException(HttpStatus.BAD_REQUEST,message); }
  private static void invalid(String message) { throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,message); }
  private static void conflict(String message) { throw new ApiException(HttpStatus.CONFLICT,message); }
}
