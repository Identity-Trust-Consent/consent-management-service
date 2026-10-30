package com.identityos.consent_management_service.web;

import com.identityos.consent_management_service.service.ElementRepositoryService;
import java.net.URI;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/consent/repository")
public class ElementRepositoryController {
  private final ElementRepositoryService service;
  public ElementRepositoryController(ElementRepositoryService service) { this.service=service; }
  @GetMapping("/{resource}")
  public Object list(@PathVariable String resource,@RequestParam(defaultValue="") String q,
      @RequestParam(defaultValue="0") int offset,@RequestParam(defaultValue="100") int limit,
      @RequestParam(defaultValue="updatedAt") String sort,@RequestParam(defaultValue="desc") String direction) {
    return service.list(resource,q,offset,limit,sort,direction);
  }
  @GetMapping("/{resource}/check")
  public Object check(@PathVariable String resource,@RequestParam String value,@RequestParam(required=false) String excludeId) { return service.check(resource,value,excludeId); }
  @GetMapping("/consent-purposes/latest-version")
  public Object latest(@RequestParam String code) { return service.latestVersion(code); }
  @GetMapping("/consent-purposes/{id}/affected-templates")
  public Object affected(@PathVariable int id) { return service.affected(id); }
  @GetMapping("/{resource}/{id}")
  public Object get(@PathVariable String resource,@PathVariable String id) { return service.find(resource,id); }
  @PostMapping("/{resource}")
  public ResponseEntity<?> create(@PathVariable String resource,@RequestBody Map<String,Object> body,@AuthenticationPrincipal Jwt user) {
    var saved=service.save(resource,null,body,user.getSubject());
    Object id=saved.get(resource.equals("data-processors")?"ouId":"id");
    return ResponseEntity.created(org.springframework.web.util.UriComponentsBuilder.fromPath("/api/v1/consent/repository/{resource}/{id}").buildAndExpand(resource,id).encode().toUri()).body(saved);
  }
  @PutMapping("/{resource}/{id}")
  public Object update(@PathVariable String resource,@PathVariable String id,@RequestBody Map<String,Object> body,@AuthenticationPrincipal Jwt user) { return service.save(resource,id,body,user.getSubject()); }
  @DeleteMapping("/{resource}/{id}")
  public ResponseEntity<Void> delete(@PathVariable String resource,@PathVariable String id) { service.delete(resource,id); return ResponseEntity.noContent().build(); }
}
