package com.identityos.consent_management_service.web;

import com.identityos.consent_management_service.service.ConsentRecordsService;
import com.identityos.consent_management_service.service.ConsentRecordsService.Filters;
import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/consent")
public class ConsentRecordsController {
  private final ConsentRecordsService service;
  public ConsentRecordsController(ConsentRecordsService service) {this.service=service;}
  @GetMapping({"/history","/notices"})
  public Object list(@RequestParam(defaultValue="reference_id") String searchType,
      @RequestParam(defaultValue="") String q,@RequestParam(required=false) String startDate,
      @RequestParam(required=false) String endDate,@RequestParam(required=false) List<String> businessProcessCodes,
      @RequestParam(required=false) List<String> noticeStatus,@RequestParam(required=false) List<String> consentStatus,
      @RequestParam(defaultValue="all") String view,@RequestParam(defaultValue="updatedAt") String sort,
      @RequestParam(defaultValue="desc") String direction,@RequestParam(defaultValue="0") int offset,
      @RequestParam(defaultValue="10") int limit) {
    return service.list(new Filters(searchType,q,startDate,endDate,businessProcessCodes,noticeStatus,consentStatus,view,sort,direction,offset,limit));
  }
  @GetMapping("/records/options") public Object options() {return service.options();}
  @GetMapping("/notices/{publicId}") public Object notice(@PathVariable String publicId) {return service.notice(publicId);}
  @GetMapping("/notices/{publicId}/consents")
  public Object noticeConsents(@PathVariable String publicId,@RequestParam(defaultValue="0") int offset,@RequestParam(defaultValue="10") int limit) {return service.noticeConsents(publicId,offset,limit);}
  @GetMapping("/consents/{publicId}") public Object consent(@PathVariable String publicId) {return service.consent(publicId);}
  @GetMapping("/consents/{publicId}/events")
  public Object events(@PathVariable String publicId,@RequestParam(defaultValue="0") int offset,@RequestParam(defaultValue="10") int limit) {return service.events(publicId,offset,limit);}
}
