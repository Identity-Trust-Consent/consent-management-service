package com.identityos.consent_management_service.service;

import com.identityos.consent_management_service.dto.CreateNoticeTemplateRequest;
import com.identityos.consent_management_service.dto.NoticeTemplateResponse;
import com.identityos.consent_management_service.repository.NoticeTemplateRepository;
import com.identityos.consent_management_service.web.ApiException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NoticeTemplateService {
  private static final Set<String> LANGUAGES = Set.of("en", "as", "bn", "brx", "doi", "gu", "hi", "kn", "ks", "kok", "mai", "ml", "mni", "mr", "ne", "or", "pa", "sa", "sat", "sd", "ta", "te", "ur");
  private final NoticeTemplateRepository repository;

  public NoticeTemplateService(NoticeTemplateRepository repository) { this.repository = repository; }

  @Transactional
  public NoticeTemplateResponse create(CreateNoticeTemplateRequest request, String actor) {
    var languages = validateLanguages(request);
    var configs = request.consentPurposes() == null ? List.<CreateNoticeTemplateRequest.ConsentPurposeConfig>of() : request.consentPurposes();
    if ("published".equals(request.status()) && configs.isEmpty()) invalid("Published templates require at least one consent purpose with processing rules.");
    repository.requireActiveBusinessUnit(request.businessUnitId());
    if (repository.codeExists(request.code())) throw new ApiException(HttpStatus.CONFLICT, "This template code already exists. Creation starts at version 1.");

    Set<Integer> purposes = new HashSet<>();
    Set<Integer> processingPurposes = new HashSet<>();
    // Validate ALL references before inserting any records.
    for (var config : configs) {
      if (!purposes.add(config.consentPurposeId())) invalid("Duplicate consent purpose in request.");
      repository.requirePublishedConsentPurpose(config.consentPurposeId());
      consentHours(config);
      for (var rule : config.processingRules()) {
        if (!processingPurposes.add(rule.processingPurposeId())) invalid("Duplicate processing purpose in request.");
        repository.requireProcessingPurpose(rule.processingPurposeId(), config.consentPurposeId());
        retentionHours(rule);
      }
    }

    int id = repository.insert(request, actor, languages);
    for (var config : configs) {
      repository.insertPurpose(id, config.consentPurposeId(), consentHours(config));
      for (var rule : config.processingRules()) repository.insertRule(id, config.consentPurposeId(), rule, actor, retentionHours(rule));
    }
    return repository.find(id);
  }

  @Transactional(readOnly = true)
  public NoticeTemplateResponse find(int id) { return repository.find(id); }

  @Transactional(readOnly = true)
  public Object list(int offset,int limit,String q,String sort,String direction) { return repository.list(offset,limit,q,sort,direction); }

  static BigDecimal consentHours(CreateNoticeTemplateRequest.ConsentPurposeConfig config) {
    if ("until_purpose_met".equals(config.durationType())) {
      if (config.consentDuration() != null || config.durationUnit() != null) invalid("until_purpose_met must not include a duration or unit.");
      return null;
    }
    if (config.consentDuration() == null || config.durationUnit() == null) invalid("custom_duration requires consentDuration and durationUnit.");
    return hours(config.consentDuration(), config.durationUnit());
  }

  static Integer retentionHours(CreateNoticeTemplateRequest.ProcessingRule rule) {
    if (rule.retentionDurationValue() == null && rule.retentionDurationUnit() == null) return null;
    if (rule.retentionDurationValue() == null || rule.retentionDurationUnit() == null) invalid("Retention duration requires both a value and a unit.");
    try { return hours(rule.retentionDurationValue(), rule.retentionDurationUnit()).intValueExact(); }
    catch (ArithmeticException exception) { throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "Retention duration must fit a positive integer number of hours."); }
  }

  private static BigDecimal hours(BigDecimal value, String unit) {
    if (value.signum() <= 0) invalid("Duration must be positive.");
    return switch (unit) {
      case "minutes" -> value.divide(BigDecimal.valueOf(60), 16, RoundingMode.HALF_UP);
      case "hours" -> value;
      case "days" -> value.multiply(BigDecimal.valueOf(24));
      case "weeks" -> value.multiply(BigDecimal.valueOf(168));
      case "months" -> value.multiply(BigDecimal.valueOf(720));
      case "years" -> value.multiply(BigDecimal.valueOf(8760));
      default -> throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "Unsupported duration unit.");
    };
  }

  private List<String> validateLanguages(CreateNoticeTemplateRequest request) {
    Set<String> languages = new LinkedHashSet<>();
    if (request.supportedLanguages() != null) languages.addAll(request.supportedLanguages());
    else {
      languages.add("en");
      if (request.translations() != null) languages.addAll(request.translations().keySet());
    }
    String defaultLanguage = request.defaultLanguage() == null ? "en" : request.defaultLanguage();
    if (languages.isEmpty() || !LANGUAGES.containsAll(languages) || !languages.contains(defaultLanguage)) invalid("Languages must use CMP language codes and include the default language.");
    if (request.translations() != null) request.translations().forEach((language, translation) -> {
      if (!languages.contains(language) || !(translation instanceof Map)) invalid("Each translation must be an object keyed by a supported language.");
    });
    // CMP Step 3 stores document TITLE -> URL, not language -> URL.
    if (request.legalDocuments() != null) request.legalDocuments().forEach((title, link) -> {
      try {
        URI uri = URI.create(link);
        if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme())) || uri.getHost() == null) invalid("Legal documents require absolute HTTP or HTTPS links.");
      } catch (IllegalArgumentException exception) { invalid("Invalid legal document link."); }
    });
    return List.copyOf(languages);
  }

  private static void invalid(String message) { throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, message); }
}
