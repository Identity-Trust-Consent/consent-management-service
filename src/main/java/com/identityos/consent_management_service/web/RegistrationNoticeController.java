package com.identityos.consent_management_service.web;

import com.identityos.consent_management_service.service.RegistrationNoticeService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/consent/registration-notices")
public class RegistrationNoticeController {
  private final RegistrationNoticeService service;
  @org.springframework.beans.factory.annotation.Value("${consent.guardian.service-secret:${GUARDIAN_CONSENT_SERVICE_SECRET:}}") private String guardianSecret;
  public RegistrationNoticeController(RegistrationNoticeService service) { this.service=service; }
  public record Create(@NotBlank @Size(max=255) String clientId,@NotBlank @Size(max=255) String dataPrincipalId,@NotBlank @Size(max=50) String templateCode,@Size(max=10) String dateOfBirth) {}
  public record VerifiedGuardian(@NotBlank @Size(max=255) String name,@NotBlank @Email @Size(max=255) String email,@NotBlank @Size(max=10) String dateOfBirth,@NotBlank String relationship,boolean declaration) {}
  public record Decision(@NotBlank String decision,@Size(max=1000) List<@NotNull @Positive Integer> selectedRuleIds,@Size(max=36) String guardianReference,@Valid VerifiedGuardian verifiedGuardian) {}
  public record Guardian(@NotBlank @Size(max=255) String name,@NotBlank @Email @Size(max=255) String email,@Size(max=10) @Pattern(regexp="|[0-9]{10}") String mobile,@NotBlank @Size(max=10) String dateOfBirth,@NotBlank String relationship,boolean declaration,
      @NotBlank @Pattern(regexp="email|phone|aadhaar|digilocker|epramaan|janparichay|meri_pehchaan|existing_verified_account|authorised_identity_token") String verificationMethod,@Size(max=12) String aadhaar,@Pattern(regexp="[0-9]{6}") String otp,@Pattern(regexp="[0-9]{6}") String demoCode) {}
  public record GuardianEmail(@NotBlank @Email @Size(max=255) String email) {}
  public record GuardianEmailCode(@NotBlank @Email @Size(max=255) String email,@NotBlank @Pattern(regexp="[0-9]{6}") String otp) {}
  @PostMapping("/{id}/guardian-email-otp/verify") public Object verifyEmailOtp(@PathVariable String id,@RequestHeader(value="X-Notice-Token",required=false) String token,@Valid @RequestBody GuardianEmailCode request) { return service.verifyGuardianEmailOtp(id,token,request.email(),request.otp()); }
  @PostMapping("/{id}/guardian-email-otp") public Object emailOtp(@PathVariable String id,@RequestHeader(value="X-Notice-Token",required=false) String token,@Valid @RequestBody GuardianEmail request) { return service.sendGuardianEmailOtp(id,token,request.email()); }
  public record SelfHistory(@NotBlank @Size(max=255) String clientId,@NotBlank @Size(max=255) String dataPrincipalId) {}
  public record GuardianHistory(@NotBlank @Size(max=255) String clientId,@NotBlank @Size(max=255) String dataPrincipalId,@NotBlank @Email @Size(max=255) String guardianEmail) {}
  @PostMapping("/self-history") public Object selfHistory(@RequestHeader(value="X-Guardian-Service-Secret",required=false) String secret,@Valid @RequestBody SelfHistory request) {
    return service.history(secret,request.clientId(),request.dataPrincipalId(),null);
  }
  @PostMapping("/guardian-history") public Object guardianHistory(@RequestHeader(value="X-Guardian-Service-Secret",required=false) String secret,@Valid @RequestBody GuardianHistory request) {
    return service.history(secret,request.clientId(),request.dataPrincipalId(),request.guardianEmail());
  }
  @PostMapping public Object create(@Valid @RequestBody Create request) { return service.create(request.clientId(),request.dataPrincipalId(),request.templateCode(),request.dateOfBirth()); }
  @GetMapping("/{id}") public Object view(@PathVariable String id,@RequestHeader(value="X-Notice-Token",required=false) String token) { return service.view(id,token); }
  @PostMapping("/{id}/decision") public Object decide(@PathVariable String id,@RequestHeader(value="X-Notice-Token",required=false) String token,@RequestHeader(value="X-Guardian-Service-Secret",required=false) String secret,@Valid @RequestBody Decision request) {
    var guardian=request.verifiedGuardian();
    if(guardian!=null) return service.decideWithVerifiedGuardian(id,token,request.decision(),request.selectedRuleIds(),secret,guardian.name(),guardian.email(),guardian.dateOfBirth(),guardian.relationship(),guardian.declaration());
    return service.decide(id,token,request.decision(),request.selectedRuleIds(),request.guardianReference());
  }
  @PostMapping("/{id}/guardian-verification") public Object guardian(@PathVariable String id,@RequestHeader(value="X-Notice-Token",required=false) String token,@Valid @RequestBody Guardian request) { return service.validateGuardian(id,token,request.name(),request.email(),request.mobile(),request.dateOfBirth(),request.relationship(),request.declaration(),request.verificationMethod(),request.aadhaar(),request.otp(),request.demoCode()); }
  public record MailboxGuardian(@NotBlank String name,@NotBlank @Email String email,@NotBlank String dateOfBirth,@NotBlank String relationship) {}
  public record GuardianHistory(@NotBlank @Size(max=255) String clientId,@NotBlank @Size(max=255) String dataPrincipalId,@NotBlank @Email @Size(max=255) String guardianEmail) {}
  public record SelfHistory(@NotBlank @Size(max=255) String clientId,@NotBlank @Size(max=255) String dataPrincipalId) {}
  @PostMapping("/self-history") public Object selfHistory(@RequestHeader(value="X-Guardian-Service-Secret",required=false) String secret,@Valid @RequestBody SelfHistory request) {
    checkSecret(secret);
    return service.selfHistory(request.clientId(),request.dataPrincipalId());
  }
  @PostMapping("/guardian-history") public Object guardianHistory(@RequestHeader(value="X-Guardian-Service-Secret",required=false) String secret,@Valid @RequestBody GuardianHistory request) {
    checkSecret(secret);
    return service.guardianHistory(request.clientId(),request.dataPrincipalId(),request.guardianEmail());
  }
  private void checkSecret(String secret) {
    if (guardianSecret.length()<32 || secret==null || !java.security.MessageDigest.isEqual(guardianSecret.getBytes(java.nio.charset.StandardCharsets.UTF_8),secret.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
      throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN);
  }
  @PostMapping("/{id}/mailbox-verification") public Object mailbox(@PathVariable String id,
      @RequestHeader(value="X-Notice-Token",required=false) String token,
      @RequestHeader(value="X-Guardian-Service-Secret",required=false) String secret,@Valid @RequestBody MailboxGuardian request) {
    checkSecret(secret);
    return service.validateMailboxGuardian(id,token,request.name(),request.email(),request.dateOfBirth(),request.relationship());
  }
}
