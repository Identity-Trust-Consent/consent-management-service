package com.identityos.consent_management_service.service;

import com.identityos.consent_management_service.repository.ElementRepository;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class NoticeAuditServiceTests {
  @Test void authenticatedDeliveryParsesProviderTokenAndCachesCredentials() throws Exception {
    var tokens=new AtomicInteger();var deliveries=new AtomicInteger();
    var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
    server.createContext("/token",exchange -> {
      assertTrue(exchange.getRequestHeaders().getFirst("Authorization").startsWith("Basic "));
      tokens.incrementAndGet();
      byte[] response="{\"access_token\":\"synthetic-test-token\",\"expires_in\":300}".getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().set("Content-Type","application/json");
      exchange.sendResponseHeaders(200,response.length);exchange.getResponseBody().write(response);exchange.close();
    });
    server.createContext("/audits/integration/platform",exchange -> {
      assertEquals("Bearer synthetic-test-token",exchange.getRequestHeaders().getFirst("Authorization"));
      deliveries.incrementAndGet();exchange.getRequestBody().readAllBytes();exchange.sendResponseHeaders(202,-1);exchange.close();
    });server.start();
    try {
      var repo=mock(ElementRepository.class);var jdbc=mock(JdbcTemplate.class);when(repo.jdbc()).thenReturn(jdbc);
      when(repo.rows(anyString())).thenReturn(List.of(Map.of("id",99,"value","{\"primaryKey\":\"test-id\"}")));
      String base="http://127.0.0.1:"+server.getAddress().getPort();
      var service=new NoticeAuditService(repo,base,true);
      org.springframework.test.util.ReflectionTestUtils.setField(service,"auditClientId","test-platform");
      org.springframework.test.util.ReflectionTestUtils.setField(service,"auditClientSecret","test-secret");
      org.springframework.test.util.ReflectionTestUtils.setField(service,"tokenUrl",base+"/token");
      service.publishPending();service.publishPending();
      assertEquals(1,tokens.get());assertEquals(2,deliveries.get());
      verify(jdbc,times(2)).update(contains("catalogue_audit_delivered"),eq(99));
    } finally {server.stop(0);}
  }
  @Test void failedDeliveryRemainsPendingAndRetryUsesSameId() throws Exception {
    var attempts=new AtomicInteger();var received=new ArrayList<String>();
    var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
    server.createContext("/audits",exchange -> {
      received.add(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
      exchange.sendResponseHeaders(attempts.incrementAndGet()==1?503:202,-1);exchange.close();
    });server.start();
    try {
      var repo=mock(ElementRepository.class);var jdbc=mock(JdbcTemplate.class);when(repo.jdbc()).thenReturn(jdbc);
      String event="{\"primaryKey\":\"stable-event-id\",\"action\":\"CONSENT_NOTICE_CREATED\"}";
      when(repo.rows(anyString())).thenReturn(List.of(Map.of("id",15,"value",event)));
      var service=new NoticeAuditService(repo,"http://127.0.0.1:"+server.getAddress().getPort(),true);
      service.publishPending();verifyNoInteractions(jdbc);
      service.publishPending();verify(jdbc).update(contains("catalogue_audit_delivered"),eq(15));
      assertEquals(List.of(event,event),received);
    } finally {server.stop(0);}
  }
}
