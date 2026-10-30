package com.identityos.consent_management_service.web;

import com.identityos.consent_management_service.service.AdminConsentService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/consent/admin-consents")
public class AdminConsentController {
  private final AdminConsentService service;
  public AdminConsentController(AdminConsentService service) {this.service=service;}
  public record Action(@NotBlank String expectedUpdatedAt,@NotBlank @Size(max=1000) String reason) {}
  @GetMapping public Object list(@RequestParam(defaultValue="") String q,@RequestParam(defaultValue="0") int offset,@RequestParam(defaultValue="10") int limit) {return service.list(q,offset,limit);}
  @PostMapping("/{id}/revoke") public Object revoke(@PathVariable String id,@Valid @RequestBody Action request,@AuthenticationPrincipal Jwt user) {return service.revoke(id,request.expectedUpdatedAt(),request.reason(),user.getSubject());}
  @PostMapping("/{id}/update") public Object update(@PathVariable String id,@Valid @RequestBody Action request,@AuthenticationPrincipal Jwt user) {return service.renew(id,request.expectedUpdatedAt(),request.reason(),user.getSubject());}
}
