package com.identityos.consent_management_service.config;

import java.util.ArrayList;
import java.util.Collection;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.server.resource.authentication.*;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class SecurityConfig {
  @Bean
  SecurityFilterChain securityFilterChain(HttpSecurity http,
      @Value("${consent.security.admin-roles}") String adminRoles) throws Exception {
    http.csrf(csrf -> csrf.disable())
        .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(auth -> auth
            .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
            .requestMatchers(HttpMethod.GET, "/api/v1/consent/given").authenticated()
            // History endpoints authenticate the trusted onboarding service with its shared secret.
            .requestMatchers(HttpMethod.POST, "/api/v1/consent/registration-notices/self-history", "/api/v1/consent/registration-notices/guardian-history").permitAll()
            .requestMatchers(HttpMethod.POST, "/api/v1/consent/registration-notices/*/guardian-email-otp/verify").permitAll()
            .requestMatchers("/api/v1/consent/integration/**").hasAuthority("SCOPE_identityos:consent")

            .requestMatchers(HttpMethod.POST, "/api/v1/consent/registration-notices", "/api/v1/consent/registration-notices/*/decision", "/api/v1/consent/registration-notices/*/guardian-verification", "/api/v1/consent/registration-notices/*/guardian-email-otp").permitAll()

            .requestMatchers(HttpMethod.POST, "/api/v1/consent/registration-notices", "/api/v1/consent/registration-notices/guardian-history", "/api/v1/consent/registration-notices/self-history", "/api/v1/consent/registration-notices/*/decision", "/api/v1/consent/registration-notices/*/guardian-verification", "/api/v1/consent/registration-notices/*/mailbox-verification").permitAll()

            .requestMatchers(HttpMethod.GET, "/api/v1/consent/registration-notices/*").permitAll()
            .requestMatchers(HttpMethod.GET, "/api/v1/consent/admin-consents")
                .hasAnyRole("privy_cgp_admin", "privy_cgp_user", "privy_auditor", "privy_data_protection_officer")
            .requestMatchers(HttpMethod.POST, "/api/v1/consent/admin-consents/*/revoke", "/api/v1/consent/admin-consents/*/update")
                .hasAnyRole("privy_cgp_admin", "privy_cgp_user")
            .requestMatchers(HttpMethod.GET, "/api/v1/consent/history", "/api/v1/consent/notices", "/api/v1/consent/notices/**", "/api/v1/consent/consents/**", "/api/v1/consent/records/options")
                .hasAnyRole("privy_cgp_admin", "privy_cgp_user", "privy_auditor", "privy_data_protection_officer")
            .requestMatchers(HttpMethod.GET, "/api/v1/consent/repository/**")
                .hasAnyRole("privy_cgp_admin", "privy_cgp_user", "privy_auditor", "privy_data_protection_officer")
            .requestMatchers("/api/v1/consent/repository/**")
                .hasAnyRole("privy_cgp_admin", "privy_cgp_user")
            .requestMatchers(HttpMethod.POST, "/api/v1/consent/notice-templates")
                .hasAnyRole("privy_cgp_admin", "privy_cgp_user")
            .requestMatchers(HttpMethod.GET, "/api/v1/consent/notice-templates/**")
                .hasAnyRole("privy_cgp_admin", "privy_cgp_user", "privy_auditor", "privy_data_protection_officer")
            .anyRequest().denyAll())
        .oauth2ResourceServer(oauth -> oauth.jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter(adminRoles))));
    return http.build();
  }

  @Bean
  JwtDecoder jwtDecoder(
      @Value("${spring.security.oauth2.resourceserver.jwt.issuer-uri}") String issuer,
      @Value("${spring.security.oauth2.resourceserver.jwt.jwk-set-uri}") String jwks,
      @Value("${consent.security.audience:}") String audience) {
    var decoder = NimbusJwtDecoder.withJwkSetUri(jwks).build();
    OAuth2TokenValidator<Jwt> accessToken = jwt -> {
      boolean valid = jwt.getSubject() != null && !jwt.getSubject().isBlank()
          && "Bearer".equals(jwt.getClaimAsString("typ"))
          && (audience.isBlank() || jwt.getAudience().contains(audience));
      return valid ? OAuth2TokenValidatorResult.success() : OAuth2TokenValidatorResult.failure(
          new OAuth2Error("invalid_token", "A valid Identity OS access token is required.", null));
    };
    decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer(issuer), accessToken));
    return decoder;
  }

  public static JwtAuthenticationConverter jwtAuthenticationConverter() {
    return jwtAuthenticationConverter("privy_cgp_admin");
  }

  public static JwtAuthenticationConverter jwtAuthenticationConverter(String adminRoles) {
    var administrators = java.util.Arrays.stream(adminRoles.split(",")).map(String::trim)
        .filter(role -> !role.isEmpty()).collect(java.util.stream.Collectors.toSet());
    var converter = new JwtAuthenticationConverter();
    var scopeConverter = new JwtGrantedAuthoritiesConverter();
    converter.setJwtGrantedAuthoritiesConverter(jwt -> {
      var authorities = new ArrayList<>(scopeConverter.convert(jwt));
      var realm = jwt.getClaimAsMap("realm_access");
      if (realm != null && realm.get("roles") instanceof Collection<?> roles) {
        roles.stream().filter(String.class::isInstance).map(String.class::cast)
            .map(role -> new SimpleGrantedAuthority("ROLE_" + role)).forEach(authorities::add);
        if (roles.stream().anyMatch(administrators::contains)) authorities.add(new SimpleGrantedAuthority("ROLE_privy_cgp_admin"));
      }
      return authorities;
    });
    return converter;
  }
}
