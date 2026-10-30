package com.identityos.consent_management_service.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import java.util.Map;

/** Repository field names follow the CMP taxonomy and purpose form. */
public final class RepositoryRequests {
  private RepositoryRequests() {}
  public record BusinessUnit(@NotBlank @Size(min=3,max=255) String name,
      @NotBlank @Size(max=50) String code, Boolean active) {}
  public record Attribute(@NotBlank @Size(min=3) String name, @NotNull Boolean pii,
      List<@NotBlank String> supportedLanguages, Map<String,Object> translations) {}
  public record SubPurpose(@NotBlank @Size(min=3,max=255) String name,
      @NotBlank @Size(max=50) String code,
      @NotBlank @Size(max=1000) String description) {}
  public record Processor(@NotBlank @Size(max=50) String ouId,
      @NotBlank @Size(min=3,max=255) String legalName,
      @NotBlank @Size(min=3,max=255) String brandName,
      @NotBlank @Size(max=21) String cin, @NotBlank String industry, @NotNull Boolean active) {}
  public record Purpose(@NotBlank @Size(min=3,max=255) String name,
      @NotBlank @Size(max=50) String code,
      @NotBlank @Size(min=8,max=1000) String description,
      @NotBlank @Pattern(regexp="draft|published") String status,
      List<@NotBlank String> supportedLanguages, Map<String,Object> translations,
      List<@NotNull @Valid ProcessingPurpose> processingPurposes,
      List<@NotNull @Positive Integer> propagateToBPIds) {}
  public record ProcessingPurpose(@Positive Integer id,
      @NotBlank String name, @NotBlank @Size(min=8,max=2000) String description,
      @NotNull @Positive Integer purposeOfProcessingId,
      @NotEmpty List<@NotBlank String> userAttributeNames,
      Map<String,Object> translations,
      List<@NotNull @Valid ProcessorMapping> dataProcessors) {}
  public record ProcessorMapping(@NotBlank String dataProcessorId,
      @NotEmpty List<@NotBlank String> userAttributeNames) {}
}
