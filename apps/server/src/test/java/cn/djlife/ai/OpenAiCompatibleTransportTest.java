package cn.djlife.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class OpenAiCompatibleTransportTest {
 @Test void sendsModelsAndStructuredCompletionWithoutLoggingSecret() throws Exception {
  var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
  var authorization=new AtomicReference<String>();var request=new AtomicReference<String>();
  server.createContext("/v1/models",exchange->{authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));byte[] body="{\"data\":[{\"id\":\"fixture\"}]}".getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);exchange.close();});
  server.createContext("/v1/chat/completions",exchange->{request.set(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));byte[] body="{\"choices\":[{\"message\":{\"content\":\"{\\\"ok\\\":true}\"}}]}".getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);exchange.close();});
  server.start();try {
   var json=new ObjectMapper();var transport=new OpenAiCompatibleTransport(json);String base="http://127.0.0.1:"+server.getAddress().getPort()+"/v1";
   assertEquals("fixture",transport.models(base,"test-secret").at("/data/0/id").asText());assertEquals("Bearer test-secret",authorization.get());
   assertEquals("{\"ok\":true}",transport.complete(base,"test-secret","fixture","test",json.readTree("{\"type\":\"object\"}")));
   assertTrue(json.readTree(request.get()).path("response_format").isMissingNode());assertTrue(json.readTree(request.get()).at("/messages/0/content").asText().contains("JSON object"));assertFalse(request.get().contains("test-secret"));
  }finally{server.stop(0);}
 }
 @Test void authenticationAndRateLimitErrorsAreClassifiedWithoutResponseBody()throws Exception {
  var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);var status=new java.util.concurrent.atomic.AtomicInteger(401);
  server.createContext("/v1/models",e->{byte[] b="sensitive-response-body".getBytes(StandardCharsets.UTF_8);e.sendResponseHeaders(status.get(),b.length);e.getResponseBody().write(b);e.close();});server.start();
  try {var transport=new OpenAiCompatibleTransport(new ObjectMapper());String base="http://127.0.0.1:"+server.getAddress().getPort()+"/v1";
   var auth=assertThrows(cn.djlife.platform.ApiException.class,()->transport.models(base,"fixture-secret"));assertEquals("AI_API_AUTH_FAILED",auth.code);assertFalse(auth.getMessage().contains("sensitive-response-body"));assertEquals("authentication",cn.djlife.analysis.AiFailure.category(auth.code));
   status.set(429);var limit=assertThrows(cn.djlife.platform.ApiException.class,()->transport.models(base,"fixture-secret"));assertEquals("AI_API_RATE_LIMITED",limit.code);assertFalse(limit.getMessage().contains("sensitive-response-body"));assertEquals("rate_limit",cn.djlife.analysis.AiFailure.category(limit.code));
  } finally {server.stop(0);}
 }
}
