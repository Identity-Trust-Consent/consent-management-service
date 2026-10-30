package com.identityos.consent_management_service.web;

import com.identityos.consent_management_service.dto.CreateNoticeTemplateRequest;
import com.identityos.consent_management_service.dto.NoticeTemplateResponse;
import com.identityos.consent_management_service.service.NoticeTemplateService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import java.net.URI;

@RestController
@RequestMapping("/api/v1/consent/notice-templates")
public class NoticeTemplateController {
  private final NoticeTemplateService service;
  public NoticeTemplateController(NoticeTemplateService service) { this.service = service; }

  @PostMapping
  public ResponseEntity<NoticeTemplateResponse> create(@Valid @RequestBody CreateNoticeTemplateRequest request, @AuthenticationPrincipal Jwt jwt) {
    var response = service.create(request, jwt.getSubject());
    return ResponseEntity.created(URI.create("/api/v1/consent/notice-templates/" + response.id())).body(response);
  }

  @GetMapping("/{id:[0-9]+}")
  public NoticeTemplateResponse find(@PathVariable int id) { return service.find(id); }

  @GetMapping
  public Object list(@RequestParam(defaultValue="0") int offset,@RequestParam(defaultValue="100") int limit,
      @RequestParam(defaultValue="") String q,@RequestParam(defaultValue="updatedAt") String sort,
      @RequestParam(defaultValue="desc") String direction) { return service.list(offset,limit,q,sort,direction); }
}
